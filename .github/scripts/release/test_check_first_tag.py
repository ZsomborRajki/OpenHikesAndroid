"""Exercise the first-tag preflight without a network or release credentials."""

import unittest

import check_first_tag


class CheckFirstTagTest(unittest.TestCase):
    def setUp(self):
        env = "/" + check_first_tag.ENV
        self.rules = {
            "id": 4, "target": "tag", "enforcement": "active",
            "conditions": {"ref_name": {"include": ["refs/tags/v*"], "exclude": []}},
            "rules": [{"type": kind} for kind in ("creation", "deletion", "update")],
            "bypass_actors": [{"actor_type": "User", "actor_id": 7, "bypass_mode": "always"}],
        }
        self.variables = [
            {"name": name, "value": "never print"} for name in (
                "UPLOAD_KEY_ALIAS", "UPLOAD_CERTIFICATE_SHA256", "PLAY_WORKLOAD_IDENTITY_PROVIDER",
                "PLAY_SERVICE_ACCOUNT"
            )
        ] + [{"name": "PLAY_RELEASE_STATUS", "value": "draft"}]
        self.policy = {"total_count": 1, "branch_policies": [{"type": "tag", "name": "v*"}]}
        self.replies = {
            "": {"owner": {"id": 7}},
            "/rulesets?per_page=100": [self.rules],
            "/rulesets/4": self.rules,
            "/environments?per_page=100": {"environments": [{"name": "google-play"}]},
            env: {
                "protection_rules": [{"type": "required_reviewers", "reviewers": [
                    {"type": "User", "reviewer": {"id": 7}}
                ]}],
                "deployment_branch_policy": {"custom_branch_policies": True, "protected_branches": False},
            },
            env + "/deployment-branch-policies": self.policy,
            env + "/secrets?per_page=100": {"secrets": [
                {"name": "UPLOAD_KEYSTORE_BASE64"}, {"name": "UPLOAD_KEYSTORE_PASSWORD"}
            ]},
            env + "/variables?per_page=100": {"variables": self.variables},
        }

    def check(self):
        problems = check_first_tag.check(self.replies.__getitem__)
        self.assertNotIn("never print", str(problems))
        return problems

    def test_owner_protected_draft(self):
        self.assertEqual(self.check(), [])

    def test_missing_environment_and_rules_are_both_reported(self):
        self.replies["/rulesets?per_page=100"] = []
        self.replies["/environments?per_page=100"] = {"environments": []}
        self.assertEqual(len(self.check()), 2)

    def test_branch_instead_of_tag_and_extra_bypass_actor(self):
        self.policy["branch_policies"][0]["type"] = "branch"
        self.rules["bypass_actors"].append({"actor_type": "Team"})
        self.assertEqual(len(self.check()), 2)

    def test_missing_credentials_and_implicit_rollout(self):
        self.variables.pop()
        self.variables[0]["value"] = ""
        self.replies["/environments/google-play/secrets?per_page=100"]["secrets"].pop()
        self.assertEqual(len(self.check()), 3)
