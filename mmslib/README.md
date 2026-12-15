# SmartiscanMmsLib

MMS PDU encoding / decoding (`android.support.v7.mms.pdu`) and the send / download helpers
(`android.support.v7.mms`), copied unchanged in behaviour from the LineageOS Messaging app
(`packages/apps/Messaging`, lineage-23.2, `src/android/support/v7/mms`), Apache License 2.0 (see the
file headers). The user chose to reuse this library instead of writing one (2026-12-15).

Local changes, all mechanical:
- `pdu/CharacterSets.java`: `androidx.collection.SimpleArrayMap` -> `android.util.ArrayMap`
- `androidx.annotation.NonNull` annotations removed
- `DefaultCarrierConfigValuesLoader.java`: `com.android.messaging.R` -> `android.support.v7.mms.R`;
  `res/xml/mms_config.xml` copied with it

Not copied: `com.android.messaging.mmslib` (persistence tied to the Messaging app); the app writes
`Telephony.Mms` itself.

Added in P2.3 stage 2a (compile need, the library had no PDU encoder): `pdu/PduComposer.java` copied from the same
Messaging app (`src/com/android/messaging/mmslib/pdu/PduComposer.java`, package renamed to
`android.support.v7.mms.pdu`, `androidx.collection.SimpleArrayMap` -> `android.util.ArrayMap`, imports of the
same-package classes dropped). Used by org.smartiscan.mms to write the m-send-req that
`SmsManager.sendMultimediaMessage` sends.
