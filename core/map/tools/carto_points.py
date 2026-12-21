"""Compile OpenStreetMap Carto (CC0) point rules and symbols from the iOS checkout.

Run from the repository root with the sibling OpenHikes checkout present:
uv run --with pillow==13.0.0 --with resvg-py==0.5.0 core/map/tools/carto_points.py

Only the generated files ship. Neither a checkout of iOS nor Python is needed to build.
"""
import io
import json
import re
from pathlib import Path

import resvg_py
from PIL import Image, ImageDraw, ImageFilter

SOURCE = Path("../OpenHikes/OpenHikes/Tiles/Vector")
OUTPUT = Path("core/map/src/main/resources")
RULES = Path("core/common/src/main/resources/openhikes-point-rules.json")
PALETTE = (SOURCE / "VectorTileDarkPalette.swift").read_text()


def colors(*roles):
    pairs = {}
    for role in roles:
        body = PALETTE.split(f"static let {role}: [Pair] = [", 1)[1].split("]", 1)[0]
        pairs.update(re.findall(r'\("(#[A-F0-9]{6})", "(#[A-F0-9]{6})"\)', body))
    return pairs


DARK = colors("ground", "lines", "points")
DARK_TEXT = DARK | colors("text")
# These already have dedicated Android symbol layers or area names. Keep the
# familiar trail symbols, their earlier zooms, and the summit height treatment.
EXISTING = set("""
drinking_water spring water_well fountain toilets shelter alpine_hut wilderness_hut
viewpoint peak volcano saddle mountain_pass camp_site caravan_site hospital clinic
doctors station halt tram_stop bus_station subway_entrance ferry_terminal
water bay strait glacier park garden recreation_ground forest wood meadow scrub
heath wetland nature_reserve national_park protected_area beach cemetery golf_course
""".split())

symbols = {}


def symbol(icon):
    name = icon.get("asset", "carto-dot")
    key = (name, icon["width"], icon["height"], icon.get("fill"))
    if key not in symbols:
        if name in symbols.values():
            name += f"-{icon['width']}x{icon['height']}-{icon['fill'][1:]}"
        assert name not in symbols.values(), name
        symbols[key] = name
    return symbols[key]


def look(bands):
    # Carto can introduce a point with a smaller mark, such as a shop's dot.
    # A name can start at a different zoom without changing the icon.
    marks = {}
    result = {}
    for band in bands:
        assert len(band["icons"]) <= 1
        for icon in band["icons"]:
            marks.setdefault(symbol(icon), band["from"])
            if "opacity" in icon:
                result["opacity"] = icon["opacity"]
        if "text" in band and "nameZoom" not in result:
            text = band["text"]
            fill = text["fill"]
            result.update(nameZoom=band["from"], ink=fill, darkInk=DARK_TEXT.get(fill, "#C2C5C9"))
            if "opacity" in text:
                result["nameOpacity"] = text["opacity"]
    assert len(marks) <= 2
    if marks:
        result["icon"], result["iconZoom"] = marks.popitem()
    if marks:
        result["smallIcon"], result["smallZoom"] = marks.popitem()
    return result


def variants(entry, restricted):
    base = "restricted" if restricted else "bands"
    areas = "restrictedAreas" if restricted else "areas"
    point = previous = look(entry[base])
    ranges = []
    for area in entry.get(areas, []):
        style = look(area["bands"])
        if style and style != previous:
            # Android varies the visibility thresholds, not the glyph, by area.
            assert style.get("icon") == point.get("icon")
            ranges.append(dict(above=area["above"], style=style))
            previous = style
    return dict(point=point, areas=ranges) if ranges else dict(point=point)


def rules():
    table = json.loads((SOURCE / "VectorTilePoints.json").read_text())
    entries = []
    for entry in table["entries"]:
        if entry["kind"] in EXISTING:
            continue
        row = {k: entry[k] for k in ("kind", "detail", "named") if k in entry}
        if entry["lowPriority"]:
            row["low"] = True
        row["normal"] = variants(entry, False)
        if "restricted" in entry:
            row["restricted"] = variants(entry, True)
        entries.append(row)
    RULES.parent.mkdir(parents=True, exist_ok=True)
    metadata = {k: v for k, v in table.items() if k != "entries"}
    RULES.write_text(json.dumps(metadata)[:-1] + ', "entries": [\n' +
                     ",\n".join(json.dumps(row) for row in entries) + "\n]}\n")


def sprite():
    # A single 2x sheet also serves mdpi devices. Leave a transparent border
    # for texture filtering and bake the halo once, out of the rendering path.
    ratio = 2
    cell = 48
    columns = 24
    count = 2 * len(symbols)
    sheet = Image.new("RGBA", (cell * columns, cell * ((count + columns - 1) // columns)))
    index = {}
    for (asset, w, h, fill), name in symbols.items():
        width, height = round(w * ratio), round(h * ratio)
        if asset == "carto-dot":
            icon = Image.new("RGBA", (width, height))
            ImageDraw.Draw(icon).ellipse((0, 0, width - 1, height - 1), fill="white")
        else:
            svg = SOURCE / "CartoIcons.xcassets" / f"{asset}.imageset" / f"{asset}.svg"
            raw = resvg_py.svg_to_bytes(svg_path=str(svg), width=width, height=height, skip_system_fonts=True)
            icon = Image.open(io.BytesIO(raw)).convert("RGBA")
        assert icon.getbbox(), name
        size = (width + 8, height + 8)
        assert max(size) <= cell, name
        alpha = Image.new("L", size)
        alpha.paste(icon.getchannel("A"), (4, 4))
        for dark in (False, True):
            x = len(index) % columns * cell
            y = len(index) // columns * cell
            color = DARK.get(fill, "#C2C5C9") if dark else fill
            mark = Image.new("RGBA", size, "#0F1113" if dark else "#FFFFFF")
            mark.putalpha(alpha.filter(ImageFilter.MaxFilter(3)).point(lambda a: round(a * .75)))
            if color:
                foreground = Image.new("RGBA", size, color)
                foreground.putalpha(alpha)
                mark.alpha_composite(foreground)
            else:
                mark.alpha_composite(icon, (4, 4))
            sheet.paste(mark, (x, y))
            key = "dark-" + name if dark else name
            index[key] = dict(x=x, y=y, width=size[0], height=size[1], pixelRatio=ratio)
    OUTPUT.mkdir(parents=True, exist_ok=True)
    sheet.save(OUTPUT / "openhikes-points.png")
    (OUTPUT / "openhikes-points.json").write_text("{\n" + ",\n".join(
        f'  "{key}": {json.dumps(value)}' for key, value in index.items()) + "\n}\n")


if __name__ == "__main__":
    rules()
    sprite()
