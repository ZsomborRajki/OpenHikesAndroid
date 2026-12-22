"""Compile OpenStreetMap Carto (CC0) point rules and symbols from the iOS checkout.

Run from the repository root with the sibling OpenHikes checkout present:
uv run --with pillow==13.0.0 --with resvg-py==0.5.0 core/map/tools/carto_points.py

Only the generated files ship. Neither a checkout of iOS nor Python is needed to build.
"""
import io
import json
import math
import re
import xml.etree.ElementTree as ET
from pathlib import Path

import resvg_py
from PIL import Image, ImageDraw, ImageFilter

SOURCE = Path("../OpenHikes/OpenHikes/Tiles/Vector")
OUTPUT = Path("core/map/src/main/resources")
RULES = Path("core/common/src/main/resources/openhikes-point-rules.json")
PALETTE = (SOURCE / "VectorTileDarkPalette.swift").read_text()
DRAWABLES = Path("core/designsystem/src/main/res/drawable")
HIKING = {"water": 16, "toilets": 16, "shelter": 16, "viewpoint": 16, "camp": 16,
          "hospital": 16, "train": 16, "lift": 6, "peak": 11, "saddle": 11}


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
# The Carto zoom from which iOS shows a sign, a bench or a bin in spare room, before Carto does,
# keyed by kind or kind=detail. Toilets are held back there until their access is known, and
# Android draws its own symbol for them.
TRAIL_ZOOMS = {key: int(zoom) for key, zoom in re.findall(
    r'"([a-z_=]+)": TrailIcon\(zoom: VectorTileStyle\.z(\d+)',
    (SOURCE / "VectorTilePointStyle.swift").read_text())}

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
    trail_zooms = {key: zoom for key, zoom in TRAIL_ZOOMS.items() if key not in EXISTING}
    assert trail_zooms, "VectorTilePointStyle.swift lists its trail icons differently now"
    for entry in table["entries"]:
        if entry["kind"] in EXISTING:
            continue
        row = {k: entry[k] for k in ("kind", "detail", "named") if k in entry}
        if entry["lowPriority"]:
            row["low"] = True
        key = "=".join(entry[k] for k in ("kind", "detail") if k in entry)
        if key in trail_zooms:
            row["trailZoom"] = trail_zooms.pop(key)
        row["normal"] = variants(entry, False)
        if "restricted" in entry:
            row["restricted"] = variants(entry, True)
        entries.append(row)
    assert not trail_zooms, trail_zooms
    RULES.parent.mkdir(parents=True, exist_ok=True)
    metadata = {k: v for k, v in table.items() if k != "entries"}
    RULES.write_text(json.dumps(metadata)[:-1] + ', "entries": [\n' +
                     ",\n".join(json.dumps(row) for row in entries) + "\n]}\n")


def distances(mask):
    """Euclidean distances to the ink, including partially covered edge pixels."""
    def squared(alpha):
        return max(0, .5 - alpha / 255) ** 2 if alpha else math.inf

    grid = [[squared(mask.getpixel((x, y))) for x in range(mask.width)] for y in range(mask.height)]
    # These are tiny. Minimize along each axis in turn, transposing between passes.
    for _ in range(2):
        grid = [[min(d + (x - i) ** 2 for i, d in enumerate(line)) for x in range(len(line))]
                for line in zip(*grid)]
    return [math.sqrt(d) for row in grid for d in row]


def hiking_symbol(name, size, ratio):
    # Reuse Android's own single-path drawables. Store signed distances so that
    # MapLibre can still set the tint and halo from the active map palette.
    side = size * ratio
    if name == "lift":
        alpha = Image.new("L", (side, side), 255)
    else:
        vector = ET.parse(DRAWABLES / f"ic_poi_{name}_24.xml").getroot()
        ns = "{http://schemas.android.com/apk/res/android}"
        path, = vector
        assert path.tag == "path" and set(path.attrib) == {ns + "fillColor", ns + "pathData"}
        width, height = (vector.attrib[ns + "viewport" + key] for key in ("Width", "Height"))
        svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} {height}">'
               f'<path d="{path.attrib[ns + "pathData"]}"/></svg>')
        raw = resvg_py.svg_to_bytes(svg_string=svg, width=side, height=side, skip_system_fonts=True)
        alpha = Image.open(io.BytesIO(raw)).getchannel("A")
    # MapLibre Compose uses an 8 dp radius and a 0.25 cutoff for an SDF painter.
    pad = 6 * ratio
    mask = Image.new("L", (side + 2 * pad, side + 2 * pad))
    mask.paste(alpha, (pad, pad))
    outside = distances(mask)
    inside = distances(mask.point(lambda a: 255 - a))
    mask.putdata([round(255 * (.75 - (a - b) / (8 * ratio))) for a, b in zip(outside, inside)])
    mark = Image.new("RGBA", mask.size)
    mark.putalpha(mask)
    return mark


def sprite():
    # A single 2x sheet also serves mdpi devices. Leave a transparent border
    # for texture filtering and bake the halo once, out of the rendering path.
    ratio = 2
    cell = 48
    columns = 24
    count = 2 * len(symbols)
    rows = (count + columns - 1) // columns
    sheet = Image.new("RGBA", (cell * columns, cell * rows + (max(HIKING.values()) + 12) * ratio))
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
    x, y = 0, rows * cell
    for name, size in HIKING.items():
        mark = hiking_symbol(name, size, ratio)
        assert x + mark.width <= sheet.width
        sheet.paste(mark, (x, y))
        index["openhikes-" + name] = dict(x=x, y=y, width=mark.width, height=mark.height,
                                         pixelRatio=ratio, sdf=True)
        x += mark.width
    OUTPUT.mkdir(parents=True, exist_ok=True)
    sheet.save(OUTPUT / "openhikes-points.png")
    (OUTPUT / "openhikes-points.json").write_text("{\n" + ",\n".join(
        f'  "{key}": {json.dumps(value)}' for key, value in index.items()) + "\n}\n")


if __name__ == "__main__":
    rules()
    sprite()
