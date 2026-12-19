# SIM inventory

Collects active SIM subscriptions using Android's SubscriptionManager
and subscription-scoped TelephonyManager.

## Features

- ICCID collection and validation
- SIM slot and subscription ID
- Physical SIM / eSIM identification
- Carrier name
- Independent console extension
- No database migration or enrollment changes

## Limitations

- Collection depends on Android permissions and OEM behavior.
- Inactive eSIM profiles are not enumerated.
- Subscription IDs are not persistent identifiers.
- SIM slot indexes do not establish an IMEI association.
- ICCIDs must not be logged or published as real test data.

## Validation

- MDMesh 0.6.4 Android build: passed.
- SIM inventory and telemetry unit tests: passed.
- Frontend extension tests: 6 passed.
- Frontend production build: passed.
- Samsung Galaxy S22, Android 16, Device Owner:
  physical SIM in slot 2 successfully reported and displayed.

Additional real-device validation on Samsung Galaxy S22, Android 16:
- Two physical SIMs successfully detected.
- Distinct ICCIDs and correct slot indexes reported.
- ICCID collection works without normal cellular network service.

Real-device eSIM validation remains pending.
