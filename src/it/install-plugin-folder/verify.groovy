import java.security.MessageDigest

def jar = new File(basedir, 'target/install-plugin-folder-1.jar')
def copy = new File(basedir, "test-plugins/${jar.name}")
assert jar.isFile()
assert copy.isFile() : "Missing installed JAR: $copy"
def sha256 = { file -> MessageDigest.getInstance('SHA-256').digest(file.bytes).encodeHex().toString() }
assert sha256(copy) == sha256(jar)
return true
