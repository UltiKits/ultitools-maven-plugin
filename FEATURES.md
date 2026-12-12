# Maven plugin features

| Area | Behavior | Reference |
| --- | --- | --- |
| English guide | Accepts text responses with a 15-second no-progress deadline, a 5-minute total cap, and a per-read timeout; keeps the cached guide on failure and warns once per framework version with a missing guide in each offline Maven build. | [Documentation extraction](README.md#extracting-developer-documentation-with-ultitoolsdocs) |
| Bundled docs | Rejects nonportable paths and collisions with the goal's own output names. Warns about a version mismatch without stopping extraction. | [Documentation extraction](README.md#extracting-developer-documentation-with-ultitoolsdocs) |
| Migration check | Runs in parallel Maven builds. Logs a warning and skips the scan when a type row's simple and qualified names disagree. | [Migration check](README.md#checking-an-upgrade-with-ultitoolscheck-migration) |
| UltiCloud publishing | Gives specific hints for unsupported version formats, oversized requests, and rejected request origins. | `UltiCloudClient.messageFor` |

The documentation and migration goals work for both module authors and external plugin developers who opt in. UltiCloud publishing is for module authors.
