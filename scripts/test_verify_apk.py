import unittest

from verify_apk import check

A = "http://schemas.android.com/apk/res/android:"
PKG = "io.github.oscar71242spec.happytv.lab"
GOOD = f'''N: android=http://schemas.android.com/apk/res/android (line=2)
  E: manifest (line=2)
    A: package="{PKG}" (Raw: "{PKG}")
      E: uses-permission (line=9)
        A: {A}name(0x01010003)="{PKG}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" (Raw: "x")
      E: application (line=12)
        A: {A}allowBackup(0x01010280)=false
          E: activity (line=20)
            A: {A}name(0x01010003)="io.github.oscar71242spec.happytv.MainActivity" (Raw: "x")
            A: {A}exported(0x01010010)=true
              E: intent-filter (line=24)
                  E: category (line=27)
                    A: {A}name(0x01010003)="android.intent.category.LEANBACK_LAUNCHER" (Raw: "x")
'''


def add(tag, *attrs):
    return GOOD + f"          E: {tag} (line=40)\n" + "".join(f"            A: {A}{a}\n" for a in attrs)


class VerifyTest(unittest.TestCase):
    def test_good(self):
        self.assertEqual([], check(GOOD, PKG))

    def test_rejects(self):
        bad = {
            "internet": add("uses-permission", 'name(0x01010003)="android.permission.INTERNET"'),
            "sdk23": add("uses-permission-sdk-23", 'name(0x01010003)="android.permission.CAMERA"'),
            "debug": GOOD.replace("allowBackup(0x01010280)=false", "debuggable(0x0101000f)=true"),
            "exported": add("receiver", 'name(0x01010003)="x.Y"', "exported(0x01010010)=true"),
            "home": add("category", 'name(0x01010003)="android.intent.category.HOME"'),
            "boot": add("action", 'name(0x01010003)="android.intent.action.BOOT_COMPLETED"'),
            "empty": "",
        }
        for name, tree in bad.items():
            with self.subTest(name):
                self.assertTrue(check(tree, PKG))


if __name__ == "__main__":
    unittest.main()
