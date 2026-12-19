# 1.9.3 release checks

Schedules and recipient lists stay on this device. Recreate them on a new phone.
Cloud backup and device transfer exclude the schedule database, alarm state, onboarding,
recipient progress and queued work. Include this limitation in the store FAQ.

Without local secure/keystore.properties the release output is unsigned. The optional
properties are storeFile (absolute or relative to the repository root), storePassword,
keyAlias and keyPassword. Never put signing files or credentials in source control.

Room exports start at v11. The 11 → 12 device migration has a schema fixture. Earlier
7 → 8 → 11 paths have SQL tests but no historical Room JSON fixtures. Before promotion,
verify an upgrade from the Play build with existing data through signed internal testing.
Recheck the SMS automation declaration, battery exception and Data safety answers.
