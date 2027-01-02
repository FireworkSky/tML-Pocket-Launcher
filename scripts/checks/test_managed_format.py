from pathlib import Path
import unittest
from unittest.mock import patch

from check_managed_format import affected_sources, needs_format_check


class ManagedFormatTest(unittest.TestCase):
    def test_full_check_and_pr_scope(self):
        source = Path("managed/Game.cs")
        self.assertTrue(needs_format_check(source, None))
        self.assertTrue(needs_format_check(source, {source}))
        self.assertFalse(needs_format_check(source, set()))
        self.assertFalse(needs_format_check(source, {Path("managed/Other.cs")}))

    def test_config_changes_cover_descendants(self):
        source = Path("managed/Tools/Game.cs")
        self.assertTrue(needs_format_check(source, {Path(".editorconfig")}))
        self.assertTrue(needs_format_check(source, {Path("managed/.editorconfig")}))
        self.assertFalse(needs_format_check(source, {Path("plugins/.editorconfig")}))

    def test_submodule_update_covers_patch_sources_only(self):
        patches = Path("external/tML-Pocket-Patches")
        self.assertTrue(needs_format_check(patches / "Game/Mod.cs", {patches}))
        self.assertFalse(needs_format_check(Path("managed/Game.cs"), {patches}))

    @patch("check_managed_format.subprocess.check_output")
    def test_paths_with_spaces_and_deleted_configs(self, output):
        output.return_value = b"managed/New file.cs\0managed/.editorconfig\0"
        self.assertEqual(affected_sources("base"), {Path("managed/New file.cs"), Path("managed/.editorconfig")})
