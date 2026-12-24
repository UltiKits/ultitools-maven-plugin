binding.setVariable('stage', 'setup')
return new GroovyShell(getClass().getClassLoader(), binding).evaluate(new File(apiVersionFixtureHooks))
