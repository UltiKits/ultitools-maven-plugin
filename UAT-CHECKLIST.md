# Maven plugin acceptance checklist

Run these checks in the plugin checkout with Maven and JDK 8 or 17. All HTTP fixtures use loopback; no UltiCloud account or Paper server is required.

| Check | Steps | Expected evidence | Source |
| --- | --- | --- | --- |
| Guide download and fallback | Run `mvn -B -Dtest=GuideCacheTest test`. | A valid text response is cached; a non-text one is not. A truncated or timed-out refresh preserves the cached guide. The stale-file case removes expired guide temporary files while preserving fresh and unrelated files. | `GuideCache.refreshGuide`, `GuideCache.download` |
| Bundle and offline warnings | Run `mvn -B -Dtest=BundleReaderTest test`. | Valid listed files are extracted. The invalid bundle cases are rejected, the mismatched bundle still extracts with a warning, and each missing guide produces one warning per framework version in an offline session, even across session clones. | `BundleReader.open`, `UltiToolsDocsMojo.copyBundle`, `UltiToolsDocsMojo.firstOfflineWarning` |
| Migration table and parallel build | Run `mvn -B -T 2 clean verify`. | The generated descriptor marks `check-migration` thread-safe; the table test rejects the inconsistent names, and the Maven Invoker builds pass. | `UltiToolsCheckMigrationMojo`, `MigrationTable.read` |
| API level check | Run `mvn -B -Dinvoker.test='api-version-*' verify`. | `api-version-too-low` and `api-version-external-plugin` fail, list `Api#added760(): void` and `Base#onAdded760(): void` as not in 7.0.0 and name 7.6.0; `api-version-sufficient` passes at 760. | `UltiToolsCheckApiVersionMojo.execute`, `ApiVersionCheck.missingFrom` |
| Publishing diagnostics | Run `mvn -B -Dtest=UltiCloudClientTest test`. | The stub's three version-request errors each produce a specific hint and preserve the request ID. | `UltiCloudClient.failure` |
