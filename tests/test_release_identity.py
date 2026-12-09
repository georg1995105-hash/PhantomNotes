import copy
import unittest
from release_identity import badging, stable_release, require_upgrade
class ReleaseIdentityTest(unittest.TestCase):
    def test_release(self):
        data = dict(tag_name="v1.1.12", draft=False, prerelease=False, assets=[dict(name="Notes.apk", digest="sha256:"+"a"*64,size=92447)])
        self.assertEqual(stable_release(data), ("v1.1.12","a"*64,92447))
        for patch in ({"tag_name":"v1.1.13-beta"}, {"prerelease":True}, {"draft":True}, {"assets":[]}, {"assets":data["assets"]*2}, {"assets":[dict(name="Notes.apk",digest=None,size=42)]}, {"assets":[dict(name="Notes.apk",digest="sha256:"+"a"*64,size=0)]}):
            altered=copy.deepcopy(data); altered.update(patch)
            with self.assertRaises(ValueError): stable_release(altered)
    def test_apk(self):
        text = "package: name='pro.veor.notes' versionCode='26' versionName='1.1.12'"
        self.assertEqual(badging(text),("1.1.12",26))
        for altered in (text.replace("pro.veor.notes","other.app"),text.replace("26","0"),text+"\napplication-debuggable",text.replace("1.1.12","1.1.12-beta")):
            with self.assertRaises(ValueError): badging(altered)
    def test_upgrade(self):
        require_upgrade(("1.1.9",23),("1.1.12",26))
        for old,new in ((("1.1.12",26),("1.1.12",26)),(("1.1.12",27),("1.1.13",26)),(("1.1.12",26),("1.1.9",29))):
            with self.assertRaises(ValueError): require_upgrade(old,new)
if __name__=="__main__": unittest.main()
