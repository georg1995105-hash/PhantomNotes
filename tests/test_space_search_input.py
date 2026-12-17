"""Regression tests for the CI search driver. No Android device is required."""
import unittest
from unittest.mock import patch
from xml.etree import ElementTree as ET

import test_space_html as html


class SearchInputTest(unittest.TestCase):
    def setUp(self):
        self.text = ""
        self.focus = False
        self.commands = []
        self.description = "Поиск на всех устройствах"
        self.truncate = False
        self.submitted = False

    def dump(self):
        root = ET.Element("hierarchy")
        ET.SubElement(root, "node", package=html.PKG, text="Пространство")
        ET.SubElement(root, "node", {"package":html.PKG, "class":"android.widget.EditText",
            "text":self.text or self.description, "focused":str(self.focus).lower()})
        if self.text:
            ET.SubElement(root, "node", {"package":html.PKG, "content-desc":"Очистить поиск"})
        return root

    def tap(self, node):
        if node.get("content-desc") == "Очистить поиск":
            self.text = ""
            self.commands.append("clear")
        else:
            self.focus = True
            self.commands.append("focus")

    def adb(self, *args):
        self.commands.append(args)
        if args[:3] == ("shell", "input", "text"):
            assert self.focus, "typing before focus"
            self.text += args[3][:-1] if self.truncate else args[3]
        elif args[-1] == "KEYCODE_ENTER":
            self.submitted = True
            self.focus = False

    def run_search(self):
        with patch.object(html, "dump", self.dump), patch.object(html, "tap", self.tap), \
             patch.object(html, "adb", self.adb), patch.object(html, "wait", return_value="result") as wait, \
             patch.object(html.time, "sleep"):
            self.wait_result = wait
            return html.find_by_search("SpacePageProof", "SpacePageProof.html")

    def test_exact_focused_input_and_existing_text_is_cleared(self):
        self.text = "previous"
        self.assertEqual(self.run_search(), "result")
        self.assertEqual(self.commands[:2], ["clear", "focus"])
        self.assertTrue(self.submitted)
        self.assertEqual(self.text, "SpacePageProof")
        self.wait_result.assert_called_once_with("SpacePageProof.html")

    def test_missed_last_letter_is_not_treated_as_missing_file(self):
        self.truncate = True
        with self.assertRaisesRegex(AssertionError, "enter SpaceP.*Space"):
            self.run_search()
        self.assertFalse(self.submitted)
        self.wait_result.assert_not_called()


if __name__ == "__main__":
    unittest.main()
