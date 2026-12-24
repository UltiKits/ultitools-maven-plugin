binding.setVariable('stage', 'verify')
return new GroovyShell(getClass().getClassLoader(), binding).evaluate(new File(apiVersionFixtureHooks))
