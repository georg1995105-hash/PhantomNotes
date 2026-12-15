"""Model S3 conditional/overwrite outcomes, never contact real storage.

These tests model two possible provider behaviours. They document why adding
precondition headers to honest clients alone cannot enforce write-once.
The actual trial must use newly authorised scoped credentials and separate
synthetic objects; this file has no endpoints or credentials.
"""
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
from threading import Barrier, Lock
import unittest


class IsolatedObjectStore:
    def __init__(self, honor_conditions=True):
        self._objects = {}
        self._guard = Lock()
        self._honor_conditions = honor_conditions

    @staticmethod
    def tag(body):
        return sha256(body).hexdigest()

    def put(self, slot, body, *, if_absent=False, if_match=None):
        with self._guard:
            old = self._objects.get(slot)
            if self._honor_conditions and (
                (if_absent and old is not None)
                or (if_match is not None and (old is None or self.tag(old) != if_match))
            ):
                return 412
            self._objects[slot] = body
            return 200

    def get(self, slot):
        with self._guard:
            return self._objects.get(slot)

    @staticmethod
    def delete(_slot):
        # A protected-write role is not permitted to delete objects.
        return 403


class WriteProtectionModel(unittest.TestCase):
    def test_create_and_stale_etag(self):
        store = IsolatedObjectStore()
        self.assertEqual(store.put("opaque-a", b"A", if_absent=True), 200)
        self.assertEqual(store.put("opaque-a", b"B", if_absent=True), 412)
        self.assertEqual(store.get("opaque-a"), b"A")
        tag_a = store.tag(b"A")
        self.assertEqual(store.put("opaque-a", b"B", if_match=tag_a), 200)
        self.assertEqual(store.put("opaque-a", b"C", if_match=tag_a), 412)
        self.assertEqual(store.get("opaque-a"), b"B")

    def test_two_honest_writers_and_one_unconditional_writer(self):
        store = IsolatedObjectStore()
        barrier = Barrier(2)

        def create(body):
            barrier.wait(timeout=3)
            return store.put("race", body, if_absent=True), body

        with ThreadPoolExecutor(2) as pool:
            result = sorted(pool.map(create, (b"A", b"B")))
        self.assertEqual([status for status, _ in result], [200, 412])
        self.assertEqual(store.get("race"), result[0][1])
        self.assertEqual(store.delete("race"), 403)
        self.assertEqual(store.get("race"), result[0][1])
        # Skipping the precondition defeats cooperative conditional creation.
        self.assertEqual(store.put("race", b"unconditional"), 200)
        self.assertEqual(store.get("race"), b"unconditional")

    def test_if_provider_ignores_conditions_readback_exposes_clobber(self):
        store = IsolatedObjectStore(honor_conditions=False)
        self.assertEqual(store.put("plain", b"A", if_absent=True), 200)
        self.assertEqual(store.put("plain", b"B", if_absent=True), 200)
        self.assertEqual(store.get("plain"), b"B")
        self.assertEqual(store.put("plain", b"C", if_match=store.tag(b"A")), 200)
        self.assertEqual(store.get("plain"), b"C")


if __name__ == "__main__":
    unittest.main()
