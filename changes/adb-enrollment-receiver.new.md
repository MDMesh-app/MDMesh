Android agent: add ADB enrollment via `com.mdmesh.agent.action.ADB_ENROLL` (`AdbEnrollReceiver`, gated by
`android.permission.DUMP`), redact `Authorization` headers in debug HTTP logging, and remove the unused
`DEV_ENROLL_TOKEN` build field (thanks @kott9ra).
