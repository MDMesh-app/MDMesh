#!/usr/bin/env python3
"""Offline JSON Schema validation suite for all proto/**/*.schema.json contracts.

Validates:
  1. All 9 proto/**/*.schema.json files are valid JSON Schema Draft 2020-12 documents
     with unique canonical `$id` URIs matching their paths under `proto/`.
  2. Every `$ref` across all schemas resolves strictly offline via `referencing.Registry`
     loaded only from local `proto/` files (failing closed on any unknown or remote URI).
  3. Every section in `proto/config-sections.json` is declared in `config-apply.schema.json`.
  4. Current Java and Kotlin producer sample payloads and shared vectors in `proto/vectors/`
     (plus read-only canonical DesiredConfig contract fixtures) conform to all 9 schemas.
  5. Malformed payloads (missing required fields, wrong JSON types, invalid enums, invalid
     RFC 3339 date-times, disallowed additional properties, conditional `privateDns` rules)
     and broken schemas (invalid syntax, dangling local/pointer `$ref`, remote `$ref`) are
     rejected.

Legacy ADR-0009 compatibility fixtures (`common/src/test/resources/contract/v1/enroll.json`,
`checkin.json`, `checkin-future.json`) are kept untouched and never modified.
"""

from __future__ import annotations

import copy
import datetime
import hashlib
import json
import re
import tempfile
import unittest
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

from jsonschema import Draft202012Validator, FormatChecker
from jsonschema.exceptions import SchemaError, ValidationError
from referencing import Registry, Resource
from referencing.exceptions import PointerToNowhere, Unresolvable
from referencing.jsonschema import DRAFT202012

REPO_ROOT = Path(__file__).resolve().parent.parent.parent
PROTO_DIR = REPO_ROOT / "proto"
CONTRACT_V1_DIR = REPO_ROOT / "common" / "src" / "test" / "resources" / "contract" / "v1"

EXPECTED_SCHEMA_URI = "https://json-schema.org/draft/2020-12/schema"
EXPECTED_ID_PREFIX = "https://mdm.local/proto/v1/"

EXPECTED_SCHEMA_FILES = (
    "agent-checkin-request.schema.json",
    "agent-checkin-response.schema.json",
    "agent-enroll-request.schema.json",
    "agent-enroll-response.schema.json",
    "capability-matrix.schema.json",
    "command-envelope.schema.json",
    "command-result.schema.json",
    "payloads/config-apply-result.schema.json",
    "payloads/config-apply.schema.json",
)

# Strict RFC 3339 date-time pattern (requires explicit timezone offset or Z).
_RFC3339_RE = re.compile(
    r"(?P<year>\d{4})-(?P<month>\d{2})-(?P<day>\d{2})"
    r"[Tt]"
    r"(?P<hour>\d{2}):(?P<minute>\d{2}):(?P<second>\d{2})"
    r"(?:\.(?P<frac>\d+))?"
    r"(?:(?P<z>[Zz])|(?P<off_sign>[+-])(?P<off_hour>\d{2}):(?P<off_minute>\d{2}))"
)

SAMPLE_REVISION = "a" * 64
SAMPLE_SHA256 = "0123456789abcdef" * 4


class OfflineRefError(RuntimeError):
    """Raised when schema resolution attempts to fetch a URI outside the local proto/ registry."""


def _forbid_remote_retrieve(uri: str) -> Resource[Any]:
    raise OfflineRefError(f"Offline schema validation forbids external $ref retrieval: {uri}")


def _build_format_checker() -> FormatChecker:
    checker = FormatChecker()

    @checker.checks("date-time")
    def _check_date_time(value: object) -> bool:
        if not isinstance(value, str):
            return True
        match = _RFC3339_RE.fullmatch(value)
        if match is None:
            return False
        # Validate calendar date (including leap years) and 00..23 / 00..59 / 00..59
        # time bounds. Leap seconds (:60) are rejected because Java/Kotlin Instant
        # and Python datetime never emit them. Fractional seconds are validated by
        # the regex (\d+) so 1+-digit precision behaves identically on Python 3.10-3.14.
        try:
            datetime.datetime(
                int(match.group("year")),
                int(match.group("month")),
                int(match.group("day")),
                int(match.group("hour")),
                int(match.group("minute")),
                int(match.group("second")),
            )
        except ValueError:
            return False
        if match.group("z") is None:
            off_hour = int(match.group("off_hour"))
            off_minute = int(match.group("off_minute"))
            if not (0 <= off_hour <= 23 and 0 <= off_minute <= 59):
                return False
        return True

    return checker


def discover_schema_files(proto_dir: Path = PROTO_DIR) -> tuple[str, ...]:
    return tuple(
        sorted(path.relative_to(proto_dir).as_posix() for path in proto_dir.rglob("*.schema.json"))
    )


def load_schemas_and_registry(
    proto_dir: Path = PROTO_DIR,
) -> tuple[dict[str, dict[str, Any]], Registry[Any]]:
    schemas: dict[str, dict[str, Any]] = {}
    resources: list[tuple[str, Resource[Any]]] = []
    seen_ids: set[str] = set()

    for rel in discover_schema_files(proto_dir):
        raw = json.loads((proto_dir / rel).read_text(encoding="utf-8"))
        if not isinstance(raw, dict):
            raise ValueError(f"proto/{rel} must contain a JSON object")
        schema_uri = raw.get("$schema")
        if schema_uri != EXPECTED_SCHEMA_URI:
            raise ValueError(f"proto/{rel} has unexpected $schema: {schema_uri!r}")
        schema_id = raw.get("$id")
        expected_id = f"{EXPECTED_ID_PREFIX}{rel}"
        if schema_id != expected_id:
            raise ValueError(f"proto/{rel} has $id={schema_id!r}, expected {expected_id!r}")
        if schema_id in seen_ids:
            raise ValueError(f"Duplicate schema $id: {schema_id}")
        seen_ids.add(schema_id)
        Draft202012Validator.check_schema(raw)
        schemas[rel] = raw
        resources.append((schema_id, Resource.from_contents(raw, default_specification=DRAFT202012)))

    registry: Registry[Any] = Registry(retrieve=_forbid_remote_retrieve).with_resources(resources)
    return schemas, registry


def collect_refs(node: Any) -> list[str]:
    refs: list[str] = []
    if isinstance(node, dict):
        ref = node.get("$ref")
        if isinstance(ref, str):
            refs.append(ref)
        for value in node.values():
            refs.extend(collect_refs(value))
    elif isinstance(node, list):
        for item in node:
            refs.extend(collect_refs(item))
    return refs


def verify_all_refs_offline(schema: dict[str, Any], registry: Registry[Any]) -> list[str]:
    base_uri = schema["$id"]
    resolver = registry.resolver(base_uri=base_uri)
    refs = collect_refs(schema)
    for ref in refs:
        resolved = resolver.lookup(ref)
        if not isinstance(resolved.contents, dict):
            raise ValueError(f"$ref {ref!r} from {base_uri} resolved to non-object schema")
    return refs


def _strip_none_values(obj: Any) -> Any:
    """Match Jackson NON_NULL / Kotlin explicitNulls=false canonical wire serialization."""
    if isinstance(obj, dict):
        return {k: _strip_none_values(v) for k, v in obj.items() if v is not None}
    if isinstance(obj, list):
        return [_strip_none_values(item) for item in obj]
    return obj


def _sample_capabilities() -> dict[str, Any]:
    return {
        "policy": [
            "wifi",
            "wifiRadio",
            "locationServices",
            "bluetooth",
            "bluetoothSharing",
            "mobileNetworks",
            "dataRoaming",
            "airplaneMode",
            "tethering",
            "outgoingCalls",
            "sms",
            "networkReset",
            "camera",
            "modifyAccounts",
            "installUnknownSources",
            "uninstallApps",
            "usbStorage",
            "usbDataSignaling",
            "usbDebugging",
            "keyguard",
            "screenshots",
            "factoryReset",
            "safeBoot",
            "dateTime",
            "kioskLockTask",
            "password",
            "systemUpdatePolicy",
            "systemSettings",
        ],
        "network": ["privateDns"],
        "appManagement": ["silentInstall", "silentUninstall", "splitApk"],
        "device": [
            "lock",
            "wipe",
            "reboot",
            "powerMode",
            "locationMode",
            "locationOff",
            "configApply",
            "kioskClearPinLockout",
            "organization",
            "connectivitySchedule",
        ],
        "remoteControl": {
            "tier": "control",
            "screenCapture": True,
            "inputInjection": True,
            "transport": ["webrtc", "websocket"],
        },
        "oem": {
            "vendor": "samsung",
            "knox": False,
        },
    }


def _sample_command_envelope() -> dict[str, Any]:
    return {
        "protocolVersion": "1.15",
        "commandId": "42-1735459200000",
        "type": "config.apply",
        "issuedAt": "2026-12-29T04:00:00Z",
        "ttlSeconds": 300,
        "requiresCapability": "device.configApply",
        "payload": {
            "revision": SAMPLE_REVISION,
            "configurationId": 7,
            "policies": {"wifi": True},
        },
    }


def _sample_command_result(status: str = "done", detail: str | None = None) -> dict[str, Any]:
    """Authentic Kotlin ProtocolJson.json output (encodeDefaults = false omits protocolVersion)."""
    result: dict[str, Any] = {
        "commandId": "42-1735459200000",
        "status": status,
        "completedAt": "2026-12-29T04:00:05Z",
    }
    if detail is not None:
        result["detail"] = detail
    return result


def _sample_capability_matrix() -> dict[str, Any]:
    """Authentic Kotlin ProtocolJson.json output (encodeDefaults = false omits protocolVersion)."""
    return {
        "agent": {"version": "0.7.0", "package": "com.mdmesh.agent"},
        "device": {
            "id": "dev-018f4b2c",
            "androidSdkInt": 34,
            "androidRelease": "14",
            "manufacturer": "Google",
            "model": "Pixel 8",
            "isDeviceOwner": True,
        },
        "capabilities": _sample_capabilities(),
    }


def _sample_config_apply_full() -> dict[str, Any]:
    return {
        "revision": SAMPLE_REVISION,
        "configurationId": 12,
        "policies": {
            "wifi": True,
            "wifiRadio": True,
            "locationServices": True,
            "bluetooth": False,
            "bluetoothSharing": False,
            "mobileNetworks": True,
            "dataRoaming": False,
            "airplaneMode": False,
            "tethering": False,
            "outgoingCalls": True,
            "sms": True,
            "networkReset": False,
            "camera": False,
            "modifyAccounts": False,
            "installUnknownSources": False,
            "uninstallApps": False,
            "usbStorage": False,
            "usbDataSignaling": False,
            "usbDebugging": False,
            "keyguard": True,
            "screenshots": False,
            "factoryReset": False,
            "safeBoot": False,
            "dateTime": False,
            "x.examplePlugin.customFlag": True,
        },
        "kiosk": {
            "mode": "launcher",
            "allowedPackages": ["com.acme.pos", "com.acme.scanner"],
            "pinPackage": "com.acme.pos",
            "features": {
                "home": True,
                "recents": False,
                "notifications": False,
                "systemInfo": True,
                "keyguard": False,
                "lockButtons": True,
                "lockVolume": True,
            },
            "exitMode": "gesture",
            "password": "s3cret",
            "theme": {
                "backgroundColor": "#101820",
                "textColor": "#ffffff",
                "iconSize": "LARGE",
                "title": "Store Kiosk",
                "backgroundImage": {
                    "url": "https://mdm.example.com/files/bg.webp",
                    "sha256": SAMPLE_SHA256,
                    "focalX": 0.5,
                    "focalY": 0.25,
                },
            },
        },
        "location": {"mode": "passive"},
        "connectivity": {"mode": "alwaysOn"},
        "appPermissions": [
            {
                "packageName": "com.acme.pos",
                "permissions": {
                    "android.permission.CAMERA": "grant",
                    "android.permission.RECORD_AUDIO": "deny",
                },
            }
        ],
        "systemUpdate": {
            "policy": "windowed",
            "windowStart": 120,
            "windowEnd": 300,
            "freezePeriods": [{"start": "11-20", "end": "12-31"}],
        },
        "organization": {
            "name": "Acme Corp",
            "lockScreenInfo": "Property of Acme Corp",
            "shortSupportMessage": "Contact IT support",
            "longSupportMessage": "Managed by Acme IT. Call +1-555-0100 for assistance.",
        },
        "system": {
            "screenTimeout": 120,
            "timeZone": "America/New_York",
            "autoTime": True,
            "autoBrightness": False,
            "brightness": 75,
            "keepScreenOn": True,
        },
        "passwordPolicy": {
            "complexity": "high",
            "maxTimeToLockSec": 300,
        },
        "privateDns": {
            "mode": "hostname",
            "host": "dns.quad9.net",
            "lock": True,
        },
        "checkInSchedule": {
            "window": {
                "days": [1, 2, 3, 4, 5],
                "startMinute": 435,
                "endMinute": 945,
            }
        },
    }


def _sample_config_apply_result() -> dict[str, Any]:
    return {
        "revision": SAMPLE_REVISION,
        "outcomes": {
            "policies.wifi": "applied",
            "policies.usbDataSignaling": "unsupported",
            "kiosk": "applied",
            "kiosk.guard": "deferred: waiting for setup wizard",
            "location": "applied",
            "connectivity": "applied",
            "appPermissions.com.acme.pos.android.permission.CAMERA": "not-requested",
            "systemUpdate": "applied",
            "organization.name": "applied",
            "system.screenTimeout": "applied",
            "passwordPolicy": "failed: device does not meet complexity",
            "privateDns": "failed",
            "checkInSchedule": "applied",
        },
    }


def _sample_enroll_request() -> dict[str, Any]:
    """Authentic Kotlin ProtocolJson.json output (encodeDefaults = false omits protocolVersion)."""
    return {
        "enrollToken": "tok_live_0123456789",
        "enrollAttempt": "attempt_0123456789abcdef",
        "hardwareId": "hw-9f86d081884c",
        "resumeOnly": False,
        "agent": {
            "version": "0.7.0",
            "package": "com.mdmesh.agent",
        },
        "device": {
            "id": "",
            "androidSdkInt": 34,
            "androidRelease": "14",
            "manufacturer": "Google",
            "model": "Pixel 8",
            "isDeviceOwner": True,
        },
        "capabilities": _sample_capabilities(),
    }


def _sample_checkin_request() -> dict[str, Any]:
    config_result_json = json.dumps(_sample_config_apply_result())
    return {
        "protocolVersion": "1.15",
        "deviceId": "dev-018f4b2c",
        "hardwareId": "hw-9f86d081884c",
        "capabilities": _sample_capabilities(),
        "results": [
            _sample_command_result(status="done", detail=config_result_json),
            _sample_command_result(status="unsupported"),
        ],
        "state": {
            "battery": 88,
            "charging": True,
            "locked": False,
            "kioskActive": True,
            "androidRelease": "14",
            "lastBootAt": 1735400000000,
            "agentVersion": "0.7.1",
            "powerMode": "adaptive",
            "appliedConfigRevision": SAMPLE_REVISION,
            "quietInSec": 20700,
            "quietForSec": 76530,
        },
        "telemetry": {
            "identity": {
                "wifiMac": "a4:5e:60:c1:22:33",
                "simSubscriptions": [
                    {
                        "iccid": "89014103211118510720",
                        "slotIndex": 0,
                        "subscriptionId": 1,
                        "embedded": True,
                        "carrierName": "Acme Mobile",
                    }
                ],
            },
            "dynamic": {
                "batteryPct": 88,
                "networkType": "wifi",
                "kioskWaitsFor": "setupWizard",
            },
            "security": {
                "pendingSystemUpdateAt": 1735450000000,
                "pendingSystemUpdateSecurityPatch": True,
                "passwordCompliant": True,
            },
        },
        "events": [
            {"type": "boot", "ts": 1735400000000, "detail": "cold boot"},
            {"type": "eventsDropped", "ts": 1735400005000, "detail": "3 older events dropped"},
        ],
    }


class ProtoJsonSchemaOfflineTests(unittest.TestCase):
    schemas: dict[str, dict[str, Any]]
    registry: Registry[Any]
    format_checker: FormatChecker
    validators: dict[str, Draft202012Validator]

    @classmethod
    def setUpClass(cls) -> None:
        cls.schemas, cls.registry = load_schemas_and_registry(PROTO_DIR)
        cls.format_checker = _build_format_checker()
        cls.validators = {
            rel: Draft202012Validator(
                schema,
                registry=cls.registry,
                format_checker=cls.format_checker,
            )
            for rel, schema in cls.schemas.items()
        }

    def _validate(self, schema_rel: str, instance: Any) -> None:
        self.validators[schema_rel].validate(instance)

    def _assert_invalid(self, schema_rel: str, instance: Any, label: str) -> None:
        with self.assertRaises(ValidationError, msg=f"{schema_rel} unexpectedly accepted {label}"):
            self.validators[schema_rel].validate(instance)

    # --- 1. Schema inventory, Draft 2020-12 meta-schema & offline $ref graph ---

    def test_all_nine_schemas_exist_and_are_valid_draft_2020_12(self) -> None:
        discovered = discover_schema_files(PROTO_DIR)
        self.assertEqual(discovered, EXPECTED_SCHEMA_FILES)
        self.assertEqual(len(discovered), 9)

        for rel, schema in self.schemas.items():
            with self.subTest(schema=rel):
                self.assertEqual(schema["$schema"], EXPECTED_SCHEMA_URI)
                self.assertEqual(schema["$id"], f"{EXPECTED_ID_PREFIX}{rel}")
                Draft202012Validator.check_schema(schema)

    def test_all_local_refs_resolve_strictly_offline(self) -> None:
        resolved_by_schema: dict[str, list[str]] = {}
        for rel, schema in self.schemas.items():
            with self.subTest(schema=rel):
                refs = verify_all_refs_offline(schema, self.registry)
                if refs:
                    resolved_by_schema[rel] = refs

        self.assertEqual(
            resolved_by_schema,
            {
                "agent-checkin-request.schema.json": [
                    "capability-matrix.schema.json#/properties/capabilities",
                    "command-result.schema.json",
                ],
                "agent-checkin-response.schema.json": [
                    "command-envelope.schema.json",
                ],
                "agent-enroll-request.schema.json": [
                    "capability-matrix.schema.json#/properties/agent",
                    "capability-matrix.schema.json#/properties/capabilities",
                ],
            },
        )

    def test_config_sections_ledger_matches_config_apply_schema(self) -> None:
        ledger = json.loads((PROTO_DIR / "config-sections.json").read_text(encoding="utf-8"))
        schema_props = self.schemas["payloads/config-apply.schema.json"]["properties"]
        for entry in ledger["sections"]:
            name = entry["name"]
            with self.subTest(section=name):
                self.assertIn(name, schema_props)

    # --- 2. Valid Java & Kotlin producer samples across all 9 schemas ---

    def test_valid_agent_enroll_request(self) -> None:
        # Authentic Kotlin ProtocolJson.json wire shape (omits default protocolVersion).
        full = _sample_enroll_request()
        self.assertNotIn("protocolVersion", full)
        self._validate("agent-enroll-request.schema.json", full)

        # Explicit protocolVersion (e.g. non-default client or explicit serialization) also validates.
        self._validate("agent-enroll-request.schema.json", {**full, "protocolVersion": "1.15"})

        minimal = {
            "enrollToken": "tok",
            "agent": {"version": "0.7.0", "package": "com.mdmesh.agent"},
            "device": {"androidSdkInt": 24, "isDeviceOwner": False},
            "capabilities": {},
        }
        self._validate("agent-enroll-request.schema.json", minimal)

        # Forward-compatible extra fields (ADR-0009 additive contract).
        with_unknown = {**minimal, "futureField": {"v": 2}}
        self._validate("agent-enroll-request.schema.json", with_unknown)

    def test_valid_agent_enroll_response(self) -> None:
        self._validate(
            "agent-enroll-response.schema.json",
            {
                "protocolVersion": "1.15",
                "deviceId": "dev-018f4b2c",
                "configurationName": "Default",
                "deviceSecret": "sec_0123456789abcdef",
                "resumeSupported": True,
            },
        )
        self._validate(
            "agent-enroll-response.schema.json",
            {"protocolVersion": "1.0", "deviceId": "dev-1"},
        )

    def test_valid_agent_checkin_request_and_network_telemetry_vectors(self) -> None:
        self._validate("agent-checkin-request.schema.json", _sample_checkin_request())

        # Pre-1.12 agent omitting protocolVersion, optional telemetry/security nulls.
        self._validate(
            "agent-checkin-request.schema.json",
            {
                "deviceId": "dev-legacy",
                "capabilities": {"device": ["lock"]},
                "telemetry": {
                    "security": {
                        "pendingSystemUpdateAt": None,
                        "pendingSystemUpdateSecurityPatch": None,
                        "passwordCompliant": None,
                    }
                },
            },
        )

        # Shared network telemetry vectors (proto/vectors/network-telemetry.json).
        net_vectors = json.loads(
            (PROTO_DIR / "vectors" / "network-telemetry.json").read_text(encoding="utf-8")
        )
        self.assertGreater(len(net_vectors["snapshots"]), 0)
        for snap in net_vectors["snapshots"]:
            with self.subTest(snapshot=snap["name"]):
                telemetry = {k: v for k, v in snap.items() if k != "name"}
                self._validate(
                    "agent-checkin-request.schema.json",
                    {
                        "protocolVersion": "1.15",
                        "deviceId": "dev-net",
                        "capabilities": _sample_capabilities(),
                        "telemetry": telemetry,
                    },
                )

    def test_valid_agent_checkin_response(self) -> None:
        self._validate(
            "agent-checkin-response.schema.json",
            {
                "protocolVersion": "1.15",
                "commands": [
                    _sample_command_envelope(),
                    {
                        "protocolVersion": "1.15",
                        "commandId": "43-1735459201000",
                        "type": "device.lock",
                        "issuedAt": "2026-12-29T04:00:01Z",
                        "requiresCapability": "device.lock",
                    },
                ],
                "installIntegrity": "required",
                "resultsAccepted": 2,
                "eventsAccepted": 2,
            },
        )
        self._validate(
            "agent-checkin-response.schema.json",
            {"protocolVersion": "1.0", "commands": []},
        )

    def test_valid_capability_matrix(self) -> None:
        # Authentic Kotlin ProtocolJson.json wire shape (omits default protocolVersion).
        matrix = _sample_capability_matrix()
        self.assertNotIn("protocolVersion", matrix)
        self._validate("capability-matrix.schema.json", matrix)

        # Explicit protocolVersion also validates.
        self._validate("capability-matrix.schema.json", {**matrix, "protocolVersion": "1.15"})

    def test_valid_command_envelope(self) -> None:
        self._validate("command-envelope.schema.json", _sample_command_envelope())
        self._validate(
            "command-envelope.schema.json",
            {
                "protocolVersion": "1.15",
                "commandId": "99",
                "type": "config.sync",
                "issuedAt": "2026-12-29T04:00:00.123456+02:00",
                "ttlSeconds": 0,
            },
        )

    def test_valid_command_result_all_statuses(self) -> None:
        for status in ("accepted", "done", "failed", "unsupported", "expired"):
            with self.subTest(status=status):
                detail = "failed: timeout" if status == "failed" else None
                sample = _sample_command_result(status=status, detail=detail)
                self.assertNotIn("protocolVersion", sample)
                self._validate("command-result.schema.json", sample)
                # Explicit protocolVersion also validates.
                self._validate(
                    "command-result.schema.json",
                    {**sample, "protocolVersion": "1.15"},
                )

    def test_valid_config_apply_full_and_contract_fixtures_and_shared_vectors(self) -> None:
        full = _sample_config_apply_full()
        self._validate("payloads/config-apply.schema.json", full)

        # Background image fit mode (1.10) without focalX/focalY, and empty appPermissions release.
        fit_variant = copy.deepcopy(full)
        fit_variant["kiosk"]["theme"]["backgroundImage"] = {
            "url": "https://mdm.example.com/files/bg.png",
            "sha256": SAMPLE_SHA256,
            "fit": "fit",
        }
        fit_variant["kiosk"]["theme"]["title"] = ""
        fit_variant["appPermissions"] = []
        fit_variant["privateDns"] = {"mode": "opportunistic"}
        self._validate("payloads/config-apply.schema.json", fit_variant)

        # Read-only reuse of canonical DesiredConfig contract fixtures + their sha256 revisions.
        for base in ("desired-config-kiosk", "desired-config-policies"):
            with self.subTest(fixture=base):
                canonical_json = (CONTRACT_V1_DIR / f"{base}.json").read_text(encoding="utf-8").strip()
                revision = (CONTRACT_V1_DIR / f"{base}.sha256").read_text(encoding="utf-8").strip()
                self.assertEqual(hashlib.sha256(canonical_json.encode("utf-8")).hexdigest(), revision)
                doc = json.loads(canonical_json)
                doc["revision"] = revision
                self._validate("payloads/config-apply.schema.json", doc)

        # Shared vectors: system-update-policy.json (valid canonical entries).
        su_vectors = json.loads(
            (PROTO_DIR / "vectors" / "system-update-policy.json").read_text(encoding="utf-8")
        )
        for vec in su_vectors["valid"]:
            with self.subTest(system_update_valid=vec["name"]):
                wire_val = _strip_none_values(vec["input"])
                self._validate(
                    "payloads/config-apply.schema.json",
                    {"revision": SAMPLE_REVISION, "configurationId": 1, "systemUpdate": wire_val},
                )

        # Shared vectors: system-settings.json (valid canonical entries).
        sys_vectors = json.loads(
            (PROTO_DIR / "vectors" / "system-settings.json").read_text(encoding="utf-8")
        )
        for vec in sys_vectors["valid"]:
            with self.subTest(system_settings_valid=vec["name"]):
                wire_val = _strip_none_values(vec["input"])
                self._validate(
                    "payloads/config-apply.schema.json",
                    {"revision": SAMPLE_REVISION, "configurationId": 1, "system": wire_val},
                )

        # Shared vectors: private-dns.json (canonical expected wire entries).
        dns_vectors = json.loads(
            (PROTO_DIR / "vectors" / "private-dns.json").read_text(encoding="utf-8")
        )
        for vec in dns_vectors["valid"]:
            with self.subTest(private_dns_valid=vec["name"]):
                self._validate(
                    "payloads/config-apply.schema.json",
                    {
                        "revision": SAMPLE_REVISION,
                        "configurationId": 1,
                        "privateDns": vec["expected"],
                    },
                )

        # Shared vectors: checkin-schedule.json (canonical expected wire entries).
        sched_vectors = json.loads(
            (PROTO_DIR / "vectors" / "checkin-schedule.json").read_text(encoding="utf-8")
        )
        for vec in sched_vectors["valid"]:
            with self.subTest(checkin_schedule_valid=vec["name"]):
                self._validate(
                    "payloads/config-apply.schema.json",
                    {
                        "revision": SAMPLE_REVISION,
                        "configurationId": 1,
                        "checkInSchedule": vec["expected"],
                    },
                )

    def test_valid_config_apply_result(self) -> None:
        self._validate("payloads/config-apply-result.schema.json", _sample_config_apply_result())
        self._validate(
            "payloads/config-apply-result.schema.json",
            {"revision": SAMPLE_REVISION, "outcomes": {}},
        )

    # --- 3. ADR-0009 legacy fixtures remain untouched ---

    def test_adr_0009_legacy_fixtures_exist_and_stay_distinct_from_strict_schema(self) -> None:
        # Legacy v1.0 fixtures are intentionally preserved verbatim per ADR-0009:
        # - enroll.json uses legacy `agent.pkg` (current schema requires `agent.package`).
        # - checkin.json omits `protocolVersion` on `results[]`, matching real Kotlin wire output.
        # - checkin-future.json omits `completedAt` on `results[]` (current schema requires it).
        enroll_legacy = json.loads((CONTRACT_V1_DIR / "enroll.json").read_text(encoding="utf-8"))
        checkin_legacy = json.loads((CONTRACT_V1_DIR / "checkin.json").read_text(encoding="utf-8"))
        checkin_future = json.loads(
            (CONTRACT_V1_DIR / "checkin-future.json").read_text(encoding="utf-8")
        )

        self.assertIn("pkg", enroll_legacy["agent"])
        self.assertNotIn("protocolVersion", checkin_legacy["results"][0])
        self.assertNotIn("completedAt", checkin_future["results"][0])

        # checkin.json conforms to agent-checkin-request.schema.json now that CommandResult
        # does not require omitted default protocolVersion on the wire.
        self._validate("agent-checkin-request.schema.json", checkin_legacy)

        # Strict offline schemas still reject missing required fields in legacy fixtures.
        self._assert_invalid("agent-enroll-request.schema.json", enroll_legacy, "legacy enroll.json")
        self._assert_invalid(
            "agent-checkin-request.schema.json", checkin_future, "legacy checkin-future.json"
        )

    # --- 4. Negative tests: missing required fields, wrong types, invalid enums, additionalProperties ---

    def test_rejects_missing_required_fields_across_all_schemas(self) -> None:
        cases: list[tuple[str, dict[str, Any], str]] = [
            (
                "agent-enroll-request.schema.json",
                {k: v for k, v in _sample_enroll_request().items() if k != "enrollToken"},
                "missing enrollToken",
            ),
            (
                "agent-enroll-request.schema.json",
                {**_sample_enroll_request(), "agent": {"version": "0.7.0"}},
                "missing agent.package via $ref",
            ),
            (
                "agent-enroll-request.schema.json",
                {**_sample_enroll_request(), "device": {"isDeviceOwner": True}},
                "missing device.androidSdkInt",
            ),
            (
                "agent-enroll-response.schema.json",
                {"protocolVersion": "1.15"},
                "missing deviceId",
            ),
            (
                "agent-enroll-response.schema.json",
                {"deviceId": "dev-1"},
                "server-emitted enroll response missing protocolVersion",
            ),
            (
                "agent-checkin-request.schema.json",
                {"capabilities": {}},
                "missing deviceId",
            ),
            (
                "agent-checkin-request.schema.json",
                {"deviceId": "dev-1"},
                "missing capabilities",
            ),
            (
                "agent-checkin-response.schema.json",
                {"protocolVersion": "1.15"},
                "missing commands",
            ),
            (
                "agent-checkin-response.schema.json",
                {"commands": []},
                "server-emitted checkin response missing protocolVersion",
            ),
            (
                "capability-matrix.schema.json",
                {
                    "agent": {"version": "0.7.0", "package": "com.mdmesh.agent"},
                    "device": {"androidSdkInt": 34, "isDeviceOwner": True},
                    "capabilities": {},
                },
                "missing device.id",
            ),
            (
                "command-envelope.schema.json",
                {"protocolVersion": "1.15", "commandId": "1", "type": "device.lock"},
                "missing issuedAt",
            ),
            (
                "command-envelope.schema.json",
                {
                    "commandId": "1",
                    "type": "device.lock",
                    "issuedAt": "2026-12-29T04:00:00Z",
                },
                "server-emitted command envelope missing protocolVersion",
            ),
            (
                "command-result.schema.json",
                {"commandId": "1", "status": "done"},
                "missing completedAt",
            ),
            (
                "payloads/config-apply.schema.json",
                {"configurationId": 1},
                "missing revision",
            ),
            (
                "payloads/config-apply.schema.json",
                {"revision": SAMPLE_REVISION},
                "missing configurationId",
            ),
            (
                "payloads/config-apply.schema.json",
                {"revision": SAMPLE_REVISION, "configurationId": 1, "systemUpdate": {}},
                "systemUpdate missing policy",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "privateDns": {"mode": "hostname"},
                },
                "privateDns hostname missing host",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "kiosk": {
                        "theme": {"backgroundImage": {"url": "https://mdm.example.com/a.png"}}
                    },
                },
                "kiosk backgroundImage missing sha256",
            ),
            (
                "payloads/config-apply-result.schema.json",
                {"revision": SAMPLE_REVISION},
                "missing outcomes",
            ),
        ]
        for schema_rel, payload, label in cases:
            with self.subTest(schema=schema_rel, case=label):
                self._assert_invalid(schema_rel, payload, label)

    def test_rejects_wrong_types_ranges_patterns_and_formats(self) -> None:
        cases: list[tuple[str, dict[str, Any], str]] = [
            (
                "agent-enroll-request.schema.json",
                {**_sample_enroll_request(), "protocolVersion": "v1.14"},
                "invalid protocolVersion pattern",
            ),
            (
                "agent-enroll-request.schema.json",
                {**_sample_enroll_request(), "protocolVersion": 114},
                "invalid protocolVersion wrong type",
            ),
            (
                "agent-enroll-request.schema.json",
                {**_sample_enroll_request(), "enrollAttempt": "too-short"},
                "enrollAttempt below 16 chars",
            ),
            (
                "agent-enroll-request.schema.json",
                {
                    **_sample_enroll_request(),
                    "device": {"androidSdkInt": 23, "isDeviceOwner": True},
                },
                "androidSdkInt below minimum 24",
            ),
            (
                "agent-enroll-response.schema.json",
                {"protocolVersion": "1.15", "deviceId": 12345},
                "deviceId integer instead of string",
            ),
            (
                "agent-checkin-request.schema.json",
                {**_sample_checkin_request(), "protocolVersion": "v1.14"},
                "checkin invalid protocolVersion pattern",
            ),
            (
                "agent-checkin-request.schema.json",
                {
                    **_sample_checkin_request(),
                    "results": [{**_sample_command_result(), "protocolVersion": "v1.14"}],
                },
                "checkin nested result invalid protocolVersion pattern via $ref",
            ),
            (
                "agent-checkin-request.schema.json",
                {
                    **_sample_checkin_request(),
                    "results": [{**_sample_command_result(), "protocolVersion": 114}],
                },
                "checkin nested result invalid protocolVersion type via $ref",
            ),
            (
                "agent-checkin-request.schema.json",
                {
                    **_sample_checkin_request(),
                    "telemetry": {"security": {"pendingSystemUpdateAt": "2026-12-29"}},
                },
                "pendingSystemUpdateAt string instead of integer|null",
            ),
            (
                "agent-checkin-request.schema.json",
                {
                    **_sample_checkin_request(),
                    "state": {**_sample_checkin_request()["state"], "quietInSec": -1},
                },
                "negative state.quietInSec",
            ),
            (
                "agent-checkin-request.schema.json",
                {
                    **_sample_checkin_request(),
                    "state": {**_sample_checkin_request()["state"], "quietForSec": -5},
                },
                "negative state.quietForSec",
            ),
            (
                "agent-checkin-request.schema.json",
                {
                    **_sample_checkin_request(),
                    "state": {**_sample_checkin_request()["state"], "quietInSec": "0"},
                },
                "string state.quietInSec",
            ),
            (
                "agent-checkin-request.schema.json",
                {
                    **_sample_checkin_request(),
                    "state": {**_sample_checkin_request()["state"], "quietForSec": True},
                },
                "boolean state.quietForSec",
            ),
            (
                "agent-checkin-response.schema.json",
                {"protocolVersion": "1.15", "commands": [], "resultsAccepted": -1},
                "negative resultsAccepted",
            ),
            (
                "agent-checkin-response.schema.json",
                {"protocolVersion": "1.15", "commands": [], "eventsAccepted": True},
                "boolean eventsAccepted instead of integer",
            ),
            (
                "capability-matrix.schema.json",
                {**_sample_capability_matrix(), "protocolVersion": "v1.14"},
                "capability-matrix invalid protocolVersion pattern",
            ),
            (
                "capability-matrix.schema.json",
                {**_sample_capability_matrix(), "protocolVersion": 114},
                "capability-matrix invalid protocolVersion wrong type",
            ),
            (
                "command-envelope.schema.json",
                {**_sample_command_envelope(), "issuedAt": "not-a-timestamp"},
                "invalid RFC 3339 issuedAt",
            ),
            (
                "command-envelope.schema.json",
                {**_sample_command_envelope(), "issuedAt": "2026-12-29"},
                "date-only issuedAt missing time and timezone",
            ),
            (
                "command-envelope.schema.json",
                {**_sample_command_envelope(), "ttlSeconds": -5},
                "negative ttlSeconds",
            ),
            (
                "command-result.schema.json",
                {**_sample_command_result(), "protocolVersion": "v1.14"},
                "command-result invalid protocolVersion pattern",
            ),
            (
                "command-result.schema.json",
                {**_sample_command_result(), "protocolVersion": 114},
                "command-result invalid protocolVersion wrong type",
            ),
            (
                "command-result.schema.json",
                {**_sample_command_result(), "completedAt": "2026-13-45T99:00:00Z"},
                "impossible RFC 3339 completedAt",
            ),
            (
                "payloads/config-apply.schema.json",
                {"revision": "not-a-sha256", "configurationId": 1},
                "invalid revision hex pattern",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "policies": {"wifi": "true"},
                },
                "string policy value instead of boolean",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "kiosk": {"theme": {"title": "x" * 81}},
                },
                "kiosk.theme.title exceeds maxLength 80",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "kiosk": {
                        "theme": {
                            "backgroundImage": {
                                "url": "https://mdm.example.com/bg.png",
                                "sha256": SAMPLE_SHA256,
                                "focalX": 1.2,
                            }
                        }
                    },
                },
                "kiosk backgroundImage focalX > 1",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "organization": {"name": "A" * 129},
                },
                "organization.name exceeds maxLength 128",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "passwordPolicy": {"maxTimeToLockSec": 14},
                },
                "passwordPolicy.maxTimeToLockSec below minimum 15",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "privateDns": {"mode": "opportunistic", "host": "dns.google"},
                },
                "privateDns opportunistic forbids host",
            ),
            (
                "payloads/config-apply-result.schema.json",
                {"revision": SAMPLE_REVISION, "outcomes": {"policies.wifi": "ok"}},
                "invalid config-apply-result outcome token",
            ),
            (
                "payloads/config-apply-result.schema.json",
                {"revision": SAMPLE_REVISION, "outcomes": {"kiosk.guard": "deferred"}},
                "deferred outcome missing required ': <reason>'",
            ),
        ]
        for schema_rel, payload, label in cases:
            with self.subTest(schema=schema_rel, case=label):
                self._assert_invalid(schema_rel, payload, label)

    def test_rfc3339_date_time_format_checker_bounds(self) -> None:
        valid_timestamps = (
            "2026-01-01T00:00:00Z",
            "2026-01-01t00:00:00z",
            "2026-01-01T00:00:00.1Z",
            "2026-01-01T00:00:00.123Z",
            "2026-01-01T00:00:00.123456789Z",
            "2026-01-01T00:00:00+00:00",
            "2026-01-01T00:00:00-00:00",
            "2026-01-01T00:00:00-07:30",
            "2026-01-01T00:00:00+23:59",
            "2024-02-29T23:59:59Z",
        )
        for ts in valid_timestamps:
            with self.subTest(valid_timestamp=ts):
                self._validate(
                    "command-result.schema.json",
                    {**_sample_command_result(), "completedAt": ts},
                )
                self._validate(
                    "command-envelope.schema.json",
                    {**_sample_command_envelope(), "issuedAt": ts},
                )

        invalid_timestamps = (
            ("offset minute 60", "2026-01-01T00:00:00+01:60"),
            ("offset minute 99", "2026-01-01T00:00:00-00:99"),
            ("offset hour 24 positive", "2026-01-01T00:00:00+24:00"),
            ("offset hour 24 negative", "2026-01-01T00:00:00-24:00"),
            ("impossible Feb 30", "2026-02-30T00:00:00Z"),
            ("non-leap Feb 29", "2026-02-29T00:00:00Z"),
            ("hour 24", "2026-01-01T24:00:00Z"),
            ("minute 60", "2026-01-01T00:60:00Z"),
            ("leap second 60 rejected", "2026-01-01T00:00:60Z"),
            ("empty fractional seconds", "2026-01-01T00:00:00.Z"),
            ("trailing newline", "2026-01-01T00:00:00Z\n"),
            ("missing timezone", "2026-01-01T00:00:00"),
            ("date only", "2026-01-01"),
        )
        for label, ts in invalid_timestamps:
            with self.subTest(invalid_timestamp=label):
                self._assert_invalid(
                    "command-result.schema.json",
                    {**_sample_command_result(), "completedAt": ts},
                    f"command-result completedAt ({label})",
                )
                self._assert_invalid(
                    "command-envelope.schema.json",
                    {**_sample_command_envelope(), "issuedAt": ts},
                    f"command-envelope issuedAt ({label})",
                )

    def test_rejects_invalid_enums_direct_and_across_refs(self) -> None:
        bad_caps = copy.deepcopy(_sample_capabilities())
        bad_caps["remoteControl"]["tier"] = "root"

        bad_transport_caps = copy.deepcopy(_sample_capabilities())
        bad_transport_caps["remoteControl"]["transport"] = ["ssh"]

        cases: list[tuple[str, dict[str, Any], str]] = [
            (
                "capability-matrix.schema.json",
                {**_sample_capability_matrix(), "capabilities": bad_caps},
                "invalid remoteControl.tier direct",
            ),
            (
                "agent-checkin-request.schema.json",
                {**_sample_checkin_request(), "capabilities": bad_caps},
                "invalid remoteControl.tier via $ref",
            ),
            (
                "agent-enroll-request.schema.json",
                {**_sample_enroll_request(), "capabilities": bad_transport_caps},
                "invalid remoteControl.transport via $ref",
            ),
            (
                "command-result.schema.json",
                {**_sample_command_result(), "status": "pending"},
                "invalid command-result status direct",
            ),
            (
                "agent-checkin-request.schema.json",
                {
                    **_sample_checkin_request(),
                    "results": [{**_sample_command_result(), "status": "pending"}],
                },
                "invalid command-result status via $ref in checkin results",
            ),
            (
                "agent-checkin-response.schema.json",
                {
                    "protocolVersion": "1.15",
                    "commands": [{**_sample_command_envelope(), "issuedAt": "not-a-date"}],
                },
                "invalid command-envelope issuedAt via $ref in checkin response",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "kiosk": {"mode": "multi"},
                },
                "invalid kiosk.mode enum",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "location": {"mode": "gps"},
                },
                "invalid location.mode enum",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "connectivity": {"mode": "eco"},
                },
                "invalid connectivity.mode enum",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "appPermissions": [
                        {"packageName": "com.acme.pos", "permissions": {"p": "allow"}}
                    ],
                },
                "invalid appPermissions grant/deny enum",
            ),
            (
                "payloads/config-apply.schema.json",
                {
                    "revision": SAMPLE_REVISION,
                    "configurationId": 1,
                    "passwordPolicy": {"complexity": "extreme"},
                },
                "invalid passwordPolicy.complexity enum",
            ),
        ]
        for schema_rel, payload, label in cases:
            with self.subTest(schema=schema_rel, case=label):
                self._assert_invalid(schema_rel, payload, label)

    def test_rejects_disallowed_additional_properties_on_closed_sections(self) -> None:
        cases: list[tuple[str, dict[str, Any]]] = [
            (
                "systemUpdate extra key",
                {"systemUpdate": {"policy": "automatic", "extra": True}},
            ),
            (
                "systemUpdate freezePeriod extra key",
                {
                    "systemUpdate": {
                        "policy": "automatic",
                        "freezePeriods": [{"start": "11-20", "end": "12-31", "label": "holiday"}],
                    }
                },
            ),
            (
                "organization extra key",
                {"organization": {"name": "Acme", "extra": "nope"}},
            ),
            (
                "system extra key",
                {"system": {"screenTimeout": 60, "unknownSubKey": True}},
            ),
            (
                "passwordPolicy extra key",
                {"passwordPolicy": {"complexity": "medium", "minLength": 8}},
            ),
            (
                "privateDns extra key",
                {"privateDns": {"mode": "opportunistic", "extra": True}},
            ),
            (
                "checkInSchedule extra key (V1-cut intervalMin)",
                {
                    "checkInSchedule": {
                        "window": {"days": [1, 2, 3, 4, 5], "startMinute": 435, "endMinute": 945},
                        "intervalMin": 15,
                    }
                },
            ),
            (
                "checkInSchedule extra key (V1-cut windowOpenJitterSec)",
                {
                    "checkInSchedule": {
                        "window": {"days": [1, 2, 3, 4, 5], "startMinute": 435, "endMinute": 945},
                        "windowOpenJitterSec": 60,
                    }
                },
            ),
            (
                "checkInSchedule window extra key",
                {
                    "checkInSchedule": {
                        "window": {
                            "days": [1],
                            "startMinute": 420,
                            "endMinute": 480,
                            "timezone": "UTC",
                        }
                    }
                },
            ),
        ]
        for label, section in cases:
            with self.subTest(case=label):
                payload = {"revision": SAMPLE_REVISION, "configurationId": 1, **section}
                self._assert_invalid("payloads/config-apply.schema.json", payload, label)

    def test_rejects_schema_enforced_invalid_shared_vectors(self) -> None:
        # Shared vectors include both JSON-Schema structural invalids and semantic invariants
        # (like IANA timezone lookup or 60-day freeze separation). Assert all schema-level invalids fail here.
        su_vectors = json.loads(
            (PROTO_DIR / "vectors" / "system-update-policy.json").read_text(encoding="utf-8")
        )
        su_schema_invalid_names = {
            "unknown-policy",
            "missing-policy",
            "policy-not-string",
            "unknown-top-level-key",
            "windowed-start-negative",
            "windowed-end-too-large",
            "windowed-start-float",
            "windowed-start-string",
            "freeze-leading-whitespace",
            "freeze-trailing-whitespace",
            "freeze-padded-whitespace",
            "freeze-short-month",
            "freeze-slash-separator",
            "freeze-impossible-month-13",
            "freeze-impossible-day-00",
            "freeze-too-many-11-periods",
            "freeze-not-array",
            "freeze-item-unknown-key",
            "freeze-item-missing-end",
            "root-null",
            "root-array",
            "root-string",
        }
        su_by_name = {v["name"]: v["input"] for v in su_vectors["invalid"]}
        for name in sorted(su_schema_invalid_names):
            with self.subTest(system_update_invalid=name):
                self._assert_invalid(
                    "payloads/config-apply.schema.json",
                    {
                        "revision": SAMPLE_REVISION,
                        "configurationId": 1,
                        "systemUpdate": su_by_name[name],
                    },
                    f"system-update-policy invalid:{name}",
                )

        sys_vectors = json.loads(
            (PROTO_DIR / "vectors" / "system-settings.json").read_text(encoding="utf-8")
        )
        sys_schema_invalid_names = {
            "root-string",
            "root-array",
            "root-number",
            "unknown-sub-key",
            "screen-timeout-below-min",
            "screen-timeout-above-max",
            "screen-timeout-float",
            "screen-timeout-string",
            "screen-timeout-boolean",
            "time-zone-number",
            "brightness-below-min",
            "brightness-above-max",
            "brightness-float",
            "brightness-string",
            "brightness-boolean",
            "auto-time-string",
            "auto-time-number",
            "auto-brightness-string",
            "keep-screen-on-number",
        }
        sys_by_name = {v["name"]: v["input"] for v in sys_vectors["invalid"]}
        for name in sorted(sys_schema_invalid_names):
            with self.subTest(system_settings_invalid=name):
                self._assert_invalid(
                    "payloads/config-apply.schema.json",
                    {
                        "revision": SAMPLE_REVISION,
                        "configurationId": 1,
                        "system": sys_by_name[name],
                    },
                    f"system-settings invalid:{name}",
                )

        dns_vectors = json.loads(
            (PROTO_DIR / "vectors" / "private-dns.json").read_text(encoding="utf-8")
        )
        dns_schema_invalid_names = {
            "missing-mode-with-lock",
            "unknown-mode-off",
            "unknown-mode-empty",
            "mode-not-string",
            "mode-uppercase",
            "unknown-top-level-key",
            "lock-not-boolean-string",
            "lock-not-boolean-int",
            "opportunistic-with-host",
            "opportunistic-with-empty-host",
            "hostname-missing-host",
            "hostname-null-host",
            "hostname-empty-host",
            "hostname-host-not-string",
            "hostname-254-char-too-long",
            "root-null",
            "root-array",
            "root-string",
        }
        dns_by_name = {v["name"]: v["input"] for v in dns_vectors["invalid"]}
        for name in sorted(dns_schema_invalid_names):
            with self.subTest(private_dns_invalid=name):
                self._assert_invalid(
                    "payloads/config-apply.schema.json",
                    {
                        "revision": SAMPLE_REVISION,
                        "configurationId": 1,
                        "privateDns": dns_by_name[name],
                    },
                    f"private-dns invalid:{name}",
                )

        sched_vectors = json.loads(
            (PROTO_DIR / "vectors" / "checkin-schedule.json").read_text(encoding="utf-8")
        )
        sched_schema_invalid_names = {
            "missing-window",
            "null-window",
            "window-not-object",
            "unknown-top-level-key",
            "unknown-window-key",
            "missing-days",
            "null-days",
            "empty-days",
            "duplicate-days",
            "day-zero",
            "day-eight",
            "day-negative",
            "start-negative",
            "start-1440",
            "end-negative",
            "end-1440",
            "missing-start-minute",
            "missing-end-minute",
            "start-float",
            "end-float",
            "start-string",
            "end-string",
            "start-boolean",
            "day-float",
            "day-string",
            "day-boolean",
            "day-null-element",
            "days-not-array",
            "root-null",
            "root-array",
            "root-string",
        }
        # Cross-field semantic cases intentionally enforced by runtime validators (Java/Kotlin/Web),
        # not by JSON Schema structural bounds.
        sched_semantic_only_invalid_names = {
            "equal-start-and-end",
            "duration-59-same-day",
            "duration-59-overnight",
            "duration-1381-same-day",
            "duration-1381-overnight",
        }
        sched_by_name = {v["name"]: v["input"] for v in sched_vectors["invalid"]}
        self.assertTrue(sched_schema_invalid_names.isdisjoint(sched_semantic_only_invalid_names))
        self.assertEqual(
            sched_schema_invalid_names | sched_semantic_only_invalid_names,
            set(sched_by_name.keys()),
        )
        for name in sorted(sched_schema_invalid_names):
            with self.subTest(checkin_schedule_invalid=name):
                self._assert_invalid(
                    "payloads/config-apply.schema.json",
                    {
                        "revision": SAMPLE_REVISION,
                        "configurationId": 1,
                        "checkInSchedule": sched_by_name[name],
                    },
                    f"checkin-schedule invalid:{name}",
                )
        for name in sorted(sched_semantic_only_invalid_names):
            with self.subTest(checkin_schedule_semantic_only=name):
                self._validate(
                    "payloads/config-apply.schema.json",
                    {
                        "revision": SAMPLE_REVISION,
                        "configurationId": 1,
                        "checkInSchedule": sched_by_name[name],
                    },
                )

        # Pin JSON Schema Draft 2020-12 integer numeric-equivalence boundary (1.0/1e0 pass schema,
        # while Java/Kotlin strict integer parsers reject them and 1.5 fails schema too).
        for literal_label, raw_json in (
            ("zero-fraction-float", '{"window":{"days":[1.0],"startMinute":420,"endMinute":480}}'),
            ("exponent-zero-fraction", '{"window":{"days":[1e0],"startMinute":420,"endMinute":480}}'),
        ):
            with self.subTest(schema_integer_equivalence=literal_label):
                self._validate(
                    "payloads/config-apply.schema.json",
                    {
                        "revision": SAMPLE_REVISION,
                        "configurationId": 1,
                        "checkInSchedule": json.loads(raw_json),
                    },
                )
        self._assert_invalid(
            "payloads/config-apply.schema.json",
            {
                "revision": SAMPLE_REVISION,
                "configurationId": 1,
                "checkInSchedule": json.loads(
                    '{"window":{"days":[1.5],"startMinute":420,"endMinute":480}}'
                ),
            },
            "non-integer float day 1.5",
        )

    def test_checkin_state_quiet_fields_bounds_and_pairing(self) -> None:
        base_state = {
            "battery": 88,
            "charging": True,
            "locked": False,
            "kioskActive": False,
            "androidRelease": "14",
            "lastBootAt": 1735400000000,
        }

        def req_with_state(extra: dict[str, Any]) -> dict[str, Any]:
            req = _sample_checkin_request()
            req["state"] = {**base_state, **extra}
            return req

        # Valid combinations: omitted, both null, boundary pairs, normal pair.
        for label, extra in (
            ("omitted", {}),
            ("both-null", {"quietInSec": None, "quietForSec": None}),
            ("closed-min", {"quietInSec": 0, "quietForSec": 1}),
            ("open-normal", {"quietInSec": 20700, "quietForSec": 76530}),
            ("max-bounds", {"quietInSec": 691199, "quietForSec": 691200}),
        ):
            with self.subTest(valid_quiet_state=label):
                self._validate("agent-checkin-request.schema.json", req_with_state(extra))

        # Invalid combinations: partial pairs, half-null pairs, out-of-range, wrong types, non-Long overflow.
        for label, extra in (
            ("only-quietInSec", {"quietInSec": 0}),
            ("only-quietForSec", {"quietForSec": 60}),
            ("only-quietInSec-null", {"quietInSec": None}),
            ("only-quietForSec-null", {"quietForSec": None}),
            ("half-null-quietForSec", {"quietInSec": 0, "quietForSec": None}),
            ("half-null-quietInSec", {"quietInSec": None, "quietForSec": 60}),
            ("quietForSec-zero", {"quietInSec": 0, "quietForSec": 0}),
            ("quietInSec-negative", {"quietInSec": -1, "quietForSec": 60}),
            ("quietInSec-691200-above-max", {"quietInSec": 691200, "quietForSec": 691200}),
            ("quietForSec-691201-above-max", {"quietInSec": 0, "quietForSec": 691201}),
            ("quietInSec-long-overflow", {"quietInSec": 9223372036854775808, "quietForSec": 60}),
            ("quietForSec-long-overflow", {"quietInSec": 0, "quietForSec": 9223372036854775808}),
            ("quietInSec-boolean", {"quietInSec": True, "quietForSec": 60}),
            ("quietForSec-boolean", {"quietInSec": 0, "quietForSec": True}),
            ("quietInSec-float", {"quietInSec": 1.5, "quietForSec": 60}),
            ("quietForSec-float", {"quietInSec": 0, "quietForSec": 1.5}),
            ("quietInSec-string", {"quietInSec": "1", "quietForSec": 60}),
            ("quietForSec-string", {"quietInSec": 0, "quietForSec": "1"}),
        ):
            with self.subTest(invalid_quiet_state=label):
                self._assert_invalid(
                    "agent-checkin-request.schema.json",
                    req_with_state(extra),
                    f"state quiet pair ({label})",
                )

    def test_checkin_schedule_vectors_jitter_and_timeline_consistency(self) -> None:
        vectors = json.loads(
            (PROTO_DIR / "vectors" / "checkin-schedule.json").read_text(encoding="utf-8")
        )
        self.assertEqual(vectors["version"], 1)
        self.assertGreater(len(vectors["jitter"]), 0)
        self.assertGreater(len(vectors["timeline"]), 0)

        def calc_jitter(device_id: str, start_local_date: str) -> tuple[str, int]:
            digest = hashlib.sha256(f"{device_id}:{start_local_date}".encode("utf-8")).digest()
            return digest.hex(), int.from_bytes(digest, "big") % 301

        def win_contains(window: dict[str, Any], iso_day: int, minute_of_day: int) -> bool:
            start = window["startMinute"]
            end = window["endMinute"]
            days = set(window["days"])
            if start < end:
                return start <= minute_of_day < end and iso_day in days
            if minute_of_day >= start:
                return iso_day in days
            if minute_of_day < end:
                prev_day = 7 if iso_day == 1 else iso_day - 1
                return prev_day in days
            return False

        for jcase in vectors["jitter"]:
            with self.subTest(jitter=jcase["name"]):
                self.assertEqual(jcase["seed"], f"{jcase['deviceId']}:{jcase['startLocalDate']}")
                sha_hex, jitter_sec = calc_jitter(jcase["deviceId"], jcase["startLocalDate"])
                self.assertEqual(jcase["sha256Hex"], sha_hex)
                self.assertEqual(jcase["jitterSec"], jitter_sec)
                self.assertGreaterEqual(jitter_sec, 0)
                self.assertLessEqual(jitter_sec, 300)

        for tcase in vectors["timeline"]:
            with self.subTest(timeline=tcase["name"]):
                tz = ZoneInfo(tcase["timeZone"])
                now_epoch = int(datetime.datetime.fromisoformat(tcase["now"]).timestamp())
                self.assertEqual(
                    tcase["nowUtc"],
                    datetime.datetime.fromtimestamp(now_epoch, tz=datetime.timezone.utc).strftime(
                        "%Y-%m-%dT%H:%M:%SZ"
                    ),
                )
                cur = ((now_epoch - 3 * 86400) // 60) * 60
                end = now_epoch + 21 * 86400
                intervals: list[dict[str, Any]] = []
                in_open = False
                open_start = 0
                while cur <= end:
                    zdt = datetime.datetime.fromtimestamp(cur, tz=datetime.timezone.utc).astimezone(tz)
                    is_open = win_contains(tcase["window"], zdt.isoweekday(), zdt.hour * 60 + zdt.minute)
                    if is_open and not in_open:
                        in_open = True
                        open_start = cur
                    elif not is_open and in_open:
                        in_open = False
                        start_date = (
                            datetime.datetime.fromtimestamp(open_start, tz=datetime.timezone.utc)
                            .astimezone(tz)
                            .date()
                            .isoformat()
                        )
                        _, jsec = calc_jitter(tcase["deviceId"], start_date)
                        eff_open = open_start + jsec
                        if eff_open < cur:
                            intervals.append(
                                {
                                    "rawOpen": open_start,
                                    "effectiveOpen": eff_open,
                                    "close": cur,
                                    "startLocalDate": start_date,
                                    "jitterSec": jsec,
                                }
                            )
                    cur += 60

                exp = tcase["expected"]
                current = next(
                    (iv for iv in intervals if iv["effectiveOpen"] <= now_epoch < iv["close"]),
                    None,
                )
                if exp["effectiveOpen"]:
                    self.assertIsNotNone(current)
                    assert current is not None
                    next_iv = next(iv for iv in intervals if iv["effectiveOpen"] >= current["close"])
                    self.assertEqual(exp["startLocalDate"], current["startLocalDate"])
                    self.assertEqual(exp["jitterSec"], current["jitterSec"])
                    self.assertEqual(
                        exp["closeAtUtc"],
                        datetime.datetime.fromtimestamp(
                            current["close"], tz=datetime.timezone.utc
                        ).strftime("%Y-%m-%dT%H:%M:%SZ"),
                    )
                    self.assertEqual(
                        exp["nextEffectiveOpenAtUtc"],
                        datetime.datetime.fromtimestamp(
                            next_iv["effectiveOpen"], tz=datetime.timezone.utc
                        ).strftime("%Y-%m-%dT%H:%M:%SZ"),
                    )
                    quiet_in = current["close"] - now_epoch
                    quiet_for = next_iv["effectiveOpen"] - now_epoch
                    if quiet_for > 691200:
                        self.assertIsNone(exp["quietInSec"])
                        self.assertIsNone(exp["quietForSec"])
                    else:
                        self.assertEqual(exp["quietInSec"], quiet_in)
                        self.assertEqual(exp["quietForSec"], quiet_for)
                else:
                    self.assertIsNone(current)
                    next_iv = next(iv for iv in intervals if iv["effectiveOpen"] > now_epoch)
                    self.assertEqual(exp["nextStartLocalDate"], next_iv["startLocalDate"])
                    self.assertEqual(exp["nextJitterSec"], next_iv["jitterSec"])
                    self.assertEqual(
                        exp["nextEffectiveOpenAtUtc"],
                        datetime.datetime.fromtimestamp(
                            next_iv["effectiveOpen"], tz=datetime.timezone.utc
                        ).strftime("%Y-%m-%dT%H:%M:%SZ"),
                    )
                    quiet_for = next_iv["effectiveOpen"] - now_epoch
                    if quiet_for > 691200:
                        self.assertIsNone(exp["quietInSec"])
                        self.assertIsNone(exp["quietForSec"])
                    else:
                        self.assertEqual(exp["quietInSec"], 0)
                        self.assertEqual(exp["quietForSec"], quiet_for)

    # --- 5. Mutation proofs: broken $ref, remote $ref, and invalid schema syntax fail closed ---

    @staticmethod
    def _has_cause(exc: BaseException, target_type: type[BaseException]) -> bool:
        cur: BaseException | None = exc
        while cur is not None:
            if isinstance(cur, target_type):
                return True
            cur = cur.__cause__ or cur.__context__
        return False

    def test_broken_local_and_pointer_and_remote_refs_fail_closed_offline(self) -> None:
        # 1. Broken relative $ref to nonexistent local schema -> Unresolvable caused by OfflineRefError.
        broken_relative = copy.deepcopy(self.schemas["agent-checkin-request.schema.json"])
        broken_relative["properties"]["capabilities"] = {"$ref": "nonexistent.schema.json"}
        with self.assertRaises(Unresolvable) as ctx_rel:
            verify_all_refs_offline(broken_relative, self.registry)
        self.assertTrue(self._has_cause(ctx_rel.exception, OfflineRefError))

        # 2. Broken JSON Pointer fragment inside an existing local schema -> PointerToNowhere.
        broken_pointer = copy.deepcopy(self.schemas["agent-checkin-request.schema.json"])
        broken_pointer["properties"]["capabilities"] = {
            "$ref": "capability-matrix.schema.json#/properties/doesNotExist"
        }
        with self.assertRaises((PointerToNowhere, Unresolvable)):
            verify_all_refs_offline(broken_pointer, self.registry)

        # 3. Remote HTTP(S) $ref -> blocked offline by fail-closed retrieve handler (zero network).
        remote_ref = copy.deepcopy(self.schemas["agent-checkin-request.schema.json"])
        remote_ref["properties"]["capabilities"] = {
            "$ref": "https://example.com/remote-untrusted.schema.json"
        }
        with self.assertRaises(Unresolvable) as ctx_remote:
            verify_all_refs_offline(remote_ref, self.registry)
        self.assertTrue(self._has_cause(ctx_remote.exception, OfflineRefError))

        with self.assertRaises(Exception) as ctx_val:
            Draft202012Validator(
                remote_ref,
                registry=self.registry,
                format_checker=self.format_checker,
            ).validate(_sample_checkin_request())
        self.assertTrue(self._has_cause(ctx_val.exception, OfflineRefError))

    def test_invalid_schema_syntax_is_rejected(self) -> None:
        bad_type = copy.deepcopy(self.schemas["command-result.schema.json"])
        bad_type["properties"]["commandId"] = {"type": "not-a-json-type"}
        with self.assertRaises(SchemaError):
            Draft202012Validator.check_schema(bad_type)

        bad_required = copy.deepcopy(self.schemas["command-result.schema.json"])
        bad_required["required"] = "commandId"
        with self.assertRaises(SchemaError):
            Draft202012Validator.check_schema(bad_required)

        bad_minimum = copy.deepcopy(self.schemas["command-envelope.schema.json"])
        bad_minimum["properties"]["ttlSeconds"] = {"type": "integer", "minimum": "zero"}
        with self.assertRaises(SchemaError):
            Draft202012Validator.check_schema(bad_minimum)

    def test_loader_rejects_bad_schema_uri_id_and_syntax_on_disk(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target = root / "sample.schema.json"

            # Wrong $schema URI
            target.write_text(
                json.dumps(
                    {
                        "$schema": "http://json-schema.org/draft-07/schema#",
                        "$id": f"{EXPECTED_ID_PREFIX}sample.schema.json",
                        "type": "object",
                    }
                ),
                encoding="utf-8",
            )
            with self.assertRaises(ValueError):
                load_schemas_and_registry(root)

            # Mismatched $id
            target.write_text(
                json.dumps(
                    {
                        "$schema": EXPECTED_SCHEMA_URI,
                        "$id": f"{EXPECTED_ID_PREFIX}wrong.schema.json",
                        "type": "object",
                    }
                ),
                encoding="utf-8",
            )
            with self.assertRaises(ValueError):
                load_schemas_and_registry(root)

            # Invalid JSON Schema keyword syntax
            target.write_text(
                json.dumps(
                    {
                        "$schema": EXPECTED_SCHEMA_URI,
                        "$id": f"{EXPECTED_ID_PREFIX}sample.schema.json",
                        "type": "not-a-type",
                    }
                ),
                encoding="utf-8",
            )
            with self.assertRaises(SchemaError):
                load_schemas_and_registry(root)


if __name__ == "__main__":
    unittest.main()
