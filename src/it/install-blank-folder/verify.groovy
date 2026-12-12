def log = new File(basedir, 'build.log').getText('UTF-8')
assert log.contains('Skipping JAR copy because pluginFolder is not configured.')
return true
