"""Read-only checks of the GitHub setup for the first internal draft. Never makes a tag."""

import json
import subprocess
import sys

REPO = "repos/ZsomborRajki/OpenHikesAndroid"
ENV = "environments/google-play"


def read(path):
    # gh defaults to GET. Never echo a response or include it in an error.
    result = subprocess.run(["gh", "api", f"{REPO}{path}"], capture_output=True, check=True)
    return json.loads(result.stdout)


def protected_tags(rule, owner):
    refs = rule.get("conditions", {}).get("ref_name", {})
    bypass = rule.get("bypass_actors", [])
    return (
        rule.get("target") == "tag"
        and rule.get("enforcement") == "active"
        and "refs/tags/v*" in refs.get("include", [])
        and not refs.get("exclude")
        and {"creation", "deletion", "update"} <= {r["type"] for r in rule["rules"]}
        and len(bypass) == 1
        and bypass[0].get("actor_type") == "User"
        and bypass[0].get("actor_id") == owner
        and bypass[0].get("bypass_mode") == "always"
    )


def check(get):
    problems = []
    owner = get("")["owner"]["id"]
    rules = get("/rulesets?per_page=100")
    if not any(protected_tags(get(f"/rulesets/{r['id']}"), owner)
               for r in rules if r["target"] == "tag" and r["enforcement"] == "active"):
        problems.append("Protect v* tags with the owner-only ruleset in step 4.")
    if not any(e["name"] == "google-play" for e in get("/environments?per_page=100")["environments"]):
        return problems + ["Create the google-play environment and complete step 4."]

    env = get(f"/{ENV}")
    reviewers = [r for rule in env["protection_rules"] if rule["type"] == "required_reviewers"
                 for r in rule["reviewers"]]
    if len(reviewers) != 1 or reviewers[0]["type"] != "User" or reviewers[0]["reviewer"]["id"] != owner:
        problems.append("Require the repository owner as the sole reviewer.")
    policy = env.get("deployment_branch_policy") or {}
    if not policy.get("custom_branch_policies") or policy.get("protected_branches"):
        problems.append("Restrict deployments to selected tags.")
    else:
        response = get(f"/{ENV}/deployment-branch-policies")
        if response["total_count"] != 1 or not any(
            p["type"] == "tag" and p["name"] == "v*" for p in response["branch_policies"]
        ):
            problems.append("Allow only v* tags to deploy.")
    names = {s["name"] for s in get(f"/{ENV}/secrets?per_page=100")["secrets"]}
    for name in ("UPLOAD_KEYSTORE_BASE64", "UPLOAD_KEYSTORE_PASSWORD"):
        if name not in names:
            problems.append(f"Missing environment secret {name}.")
    variables = {v["name"]: v["value"] for v in get(f"/{ENV}/variables?per_page=100")["variables"]}
    for name in ("UPLOAD_KEY_ALIAS", "UPLOAD_CERTIFICATE_SHA256", "PLAY_WORKLOAD_IDENTITY_PROVIDER",
                 "PLAY_SERVICE_ACCOUNT"):
        if not variables.get(name, "").strip():
            problems.append(f"Missing environment variable {name}.")
    if variables.get("PLAY_RELEASE_STATUS") != "draft":
        problems.append("Set PLAY_RELEASE_STATUS to draft for the first tag. The default releases to testers.")
    return problems


def main():
    try:
        problems = check(read)
    except (OSError, ValueError, KeyError, TypeError, subprocess.CalledProcessError):
        print("Could not verify GitHub settings. Check gh access and follow step 4 manually.", file=sys.stderr)
        return 2
    for problem in problems:
        print(problem)
    if problems:
        return 1
    print("GitHub settings found. Check Play Console, signing and federation separately before tagging.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
