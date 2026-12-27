import { useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { flushSync } from 'react-dom';
import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import {
  bundleErrorText,
  commitUpload,
  findCustomerAppByPkg,
  getVersions,
  listApplications,
  saveAndroidApplication,
  saveApplicationVersion,
  uploadApk,
  uploadBundle,
  type Application,
  type BundleUploadResult,
} from '../api/applications';
import { ApiError } from '../api/client';
import { useAuth } from '../auth/AuthContext';
import {
  Badge,
  Button,
  ButtonAnchor,
  Callout,
  Card,
  CardHeader,
  Field,
  FileDropZone,
  Grid,
  GridCell,
  FileReadPanel,
  IconCheck,
  IconDownload,
  IconPlus,
  IconWarning,
  Input,
  Segmented,
  Stepper,
  useAttempt,
  useToast,
} from '../ui';
import { EXT_SOURCES, SHA256_HEX, isBundleName, isHostedHere, type DeploySubject } from '../data/apps';
import { CORE_ACTION_ACCESS } from '../ext/core/access';
import { usePermission } from '../ext/permissions';
import { FILE_ACCEPT, FILE_EXTS, errorText, formatBytes } from './appsModel';

type Mode = 'upload' | 'link';
/** What stops a save, in the form's order: no file read, a read file MDMesh couldn't host, no link, and so on. */
type Problem = 'file' | 'host' | 'url' | 'pkg' | 'sha';

const messages = defineMessages<{
  uploading: { name: string };
  reading: { name: string };
  needFile: NoMessageValues;
  needLink: NoMessageValues;
  needPackage: NoMessageValues;
  apkReadyTitle: NoMessageValues;
  apkReadyAdded: NoMessageValues;
  apkReadyHosted: NoMessageValues;
  apkReadyNotAdded: { reason: string };
  bundleReadyTitle: NoMessageValues;
  bundleReadyAdded: { count: number };
  bundleReadyHosted: { count: number };
  bundleReadyNotAdded: { count: number; reason: string };
  addedTitle: NoMessageValues;
  addedBody: { name: string };
  addFailedTitle: NoMessageValues;
  saveRejected: NoMessageValues;
  noAddPermissionTitle: NoMessageValues;
  noAddPermissionBody: NoMessageValues;
  versionAddedTitle: NoMessageValues;
  versionAddedBody: { version: string; name: string };
  versionUpdatedTitle: NoMessageValues;
  versionUpdatedBody: { version: string; name: string };
  versionSavedTitle: NoMessageValues;
  versionSavedBody: { version: string; name: string };
  versionSaveFailedTitle: NoMessageValues;
  versionNoPermissionHostedTitle: NoMessageValues;
  versionNoPermissionLinkTitle: NoMessageValues;
  versionNoPermissionBody: NoMessageValues;
  hintSaved: NoMessageValues;
  hintUnsaved: NoMessageValues;
}>({
  uploading: { id: 'apps.custom.upload.sending', defaultMessage: 'Uploading {name}' },
  reading: { id: 'apps.custom.upload.reading', defaultMessage: 'Reading {name}' },
  needFile: { id: 'apps.custom.error.file', defaultMessage: 'Choose an APK or a split bundle first.' },
  needLink: { id: 'apps.custom.error.link', defaultMessage: 'Enter the link to the APK.' },
  needPackage: { id: 'apps.custom.error.package', defaultMessage: 'Enter the package name.' },
  apkReadyTitle: { id: 'apps.custom.apk.ready', defaultMessage: 'APK ready' },
  apkReadyAdded: {
    id: 'apps.custom.apk.readyAdded',
    defaultMessage: 'Hosted, added to your Library — review and deploy.',
  },
  apkReadyHosted: {
    id: 'apps.custom.apk.readyHosted',
    defaultMessage: 'Details filled in — review and deploy.',
  },
  apkReadyNotAdded: {
    id: 'apps.custom.apk.readyNotAdded',
    defaultMessage: 'Hosted — review and deploy. Could not add to Library: {reason}',
  },
  bundleReadyTitle: { id: 'apps.custom.bundle.ready', defaultMessage: 'Bundle ready' },
  bundleReadyAdded: {
    id: 'apps.custom.bundle.readyAdded',
    defaultMessage:
      '{count, plural, one {# split hosted — added to your Library.} other {# splits hosted — added to your Library.}}',
  },
  bundleReadyHosted: {
    id: 'apps.custom.bundle.readyHosted',
    defaultMessage: '{count, plural, one {# split hosted.} other {# splits hosted.}}',
  },
  bundleReadyNotAdded: {
    id: 'apps.custom.bundle.readyNotAdded',
    defaultMessage:
      '{count, plural, one {# split hosted. Could not add to Library: {reason}} other {# splits hosted. Could not add to Library: {reason}}}',
  },
  addedTitle: { id: 'apps.custom.library.added', defaultMessage: 'Added to Library' },
  addedBody: {
    id: 'apps.custom.library.addedBody',
    defaultMessage: '{name} is in your Library — now assignable to a configuration.',
  },
  addFailedTitle: { id: 'apps.custom.library.addFailed', defaultMessage: 'Could not add to Library' },
  saveRejected: { id: 'apps.custom.library.saveRejected', defaultMessage: 'The server rejected the save.' },
  noAddPermissionTitle: { id: 'apps.custom.library.noPermission', defaultMessage: 'Cannot add to Library' },
  noAddPermissionBody: {
    id: 'apps.custom.library.noPermissionBody',
    defaultMessage: 'Your role cannot add new apps to the Library.',
  },
  versionAddedTitle: { id: 'apps.custom.version.added', defaultMessage: 'New version added' },
  versionAddedBody: {
    id: 'apps.custom.version.addedBody',
    defaultMessage: 'Added v{version} to {name}. Configurations following latest versions will update.',
  },
  versionUpdatedTitle: { id: 'apps.custom.version.updated', defaultMessage: 'Version updated' },
  versionUpdatedBody: {
    id: 'apps.custom.version.updatedBody',
    defaultMessage: 'Updated v{version} of {name}.',
  },
  versionSavedTitle: { id: 'apps.custom.version.saved', defaultMessage: 'Version saved' },
  versionSavedBody: {
    id: 'apps.custom.version.savedBody',
    defaultMessage: 'Saved v{version} for {name}.',
  },
  versionSaveFailedTitle: { id: 'apps.custom.version.saveFailed', defaultMessage: 'Could not save version' },
  versionNoPermissionHostedTitle: {
    id: 'apps.custom.version.noPermissionHosted',
    defaultMessage: 'Hosted for one-off deploy',
  },
  versionNoPermissionLinkTitle: {
    id: 'apps.custom.version.noPermissionLink',
    defaultMessage: 'One-off deploy only',
  },
  versionNoPermissionBody: {
    id: 'apps.custom.version.noPermissionBody',
    defaultMessage: 'Your role cannot add versions to existing Library apps.',
  },
  hintSaved: {
    id: 'apps.custom.hint.saved',
    defaultMessage:
      'In your Library. New apps reach devices only when deployed or added to a configuration; configurations set to follow latest versions update automatically when a new version is registered.',
  },
  hintUnsaved: {
    id: 'apps.custom.hint.unsaved',
    defaultMessage:
      'New apps reach devices only when deployed or added to a configuration. Registering a new version of an existing app automatically updates configurations set to follow latest versions.',
  },
});

interface LibraryEntryInput {
  name: string;
  pkg: string;
  version?: string;
  versionCode?: number;
  url?: string;
  parts?: string;
  sha256?: string;
}

type RegisterSource = 'apk' | 'bundle' | 'manual';

interface FileInfo {
  name: string;
  size: number;
  /** Set once the server has read the file. */
  read: boolean;
  /** Why the file could not be used (alert panel). */
  error?: string;
}

/**
 * Custom APK: upload a file (APK or split bundle) or use a link, check the details, add it to the library
 * and/or deploy it. Behaviour is the classic CustomSource's: an upload is hosted and registered in the library at
 * once; "Add to library" is the manual path for links and the retry when that registration failed.
 */
export function AppsCustom({
  tabs,
  baseUrl,
  onDeploy,
  onLibraryChanged,
}: {
  tabs: ReactNode;
  baseUrl: string | null;
  /** Left out for a role that may not deploy at all (neither push to devices nor add to a configuration). */
  onDeploy?: (s: DeploySubject) => void;
  /** A library entry was created or found (refresh the list and the tab count). */
  onLibraryChanged: () => void;
}) {
  const { user } = useAuth();
  const toast = useToast();
  const uploads = useAttempt('app-upload');
  const intl = useIntl();
  const headId = useId();
  const fileErrorId = useId();
  // Uploading needs edit_files, adding new apps needs edit_applications, and adding versions to existing apps needs
  // edit_application_versions (ext/core/access.ts). Without edit_files only the link is offered; without
  // edit_applications or edit_application_versions, an upload is hosted for one-off deploy only.
  const canUpload = usePermission(CORE_ACTION_ACCESS.uploadFile);
  const canAdd = usePermission(CORE_ACTION_ACCESS.addApp);
  const canEditVersions = usePermission(CORE_ACTION_ACCESS.editAppVersions);
  const canRegister = canAdd || canEditVersions;
  const [mode, setMode] = useState<Mode>(canUpload ? 'upload' : 'link');
  const [query, setQuery] = useState('');
  const [name, setName] = useState('');
  const [url, setUrl] = useState('');
  const [pkg, setPkg] = useState('');
  const [pkgFromFile, setPkgFromFile] = useState(false);
  const [version, setVersion] = useState('');
  const [vc, setVc] = useState('');
  const [sha, setSha] = useState('');
  const [shaTouched, setShaTouched] = useState(false);
  // The URL of the file uploaded here: the server hashes it itself. Any other URL needs its SHA-256 entered, since
  // the agent only installs an APK whose hash it can verify.
  const [hostedUrl, setHostedUrl] = useState('');
  const [bundle, setBundle] = useState<BundleUploadResult | null>(null);
  const [savedAppId, setSavedAppId] = useState<number | undefined>(undefined);
  const [uploading, setUploading] = useState(false);
  const [savingToLibrary, setSavingToLibrary] = useState(false);
  const [file, setFile] = useState<FileInfo | null>(null);
  /** The fraction of the file sent, while uploading. */
  const [progress, setProgress] = useState<number | undefined>(undefined);
  const upload = useRef<AbortController | null>(null);
  const manualSave = useRef<AbortController | null>(null);
  // Leaving the page stops an upload and every step after it (hosting the file, adding it to the library), so none
  // runs after the admin has gone. A step already sent to the server still completes there.
  useEffect(
    () => () => {
      manualSave.current?.abort();
      upload.current?.abort();
    },
    [],
  );
  /** Set by a click on Add or Deploy: from then on, each field says what it is missing. */
  const [tried, setTried] = useState(false);
  const fileButton = useRef<HTMLButtonElement>(null);
  const useLinkButton = useRef<HTMLButtonElement>(null);
  const linkInput = useRef<HTMLInputElement>(null);
  const pkgInput = useRef<HTMLInputElement>(null);
  const shaInput = useRef<HTMLInputElement>(null);

  const isMultiPart = !!bundle && bundle.parts.length > 1;
  /** The single URL this app installs from: the hosted upload, a single-part bundle's part, or the typed link. */
  const effectiveUrl = mode === 'link' ? url.trim() : bundle ? (bundle.parts.length === 1 ? bundle.parts[0].url : '') : hostedUrl;
  // A URL this console didn't just upload, and not one MDMesh hosts: the admin must supply the APK's SHA-256.
  const externalUrl = mode === 'link' && effectiveUrl !== '' && effectiveUrl !== hostedUrl && !isHostedHere(effectiveUrl, baseUrl);
  const shaTrim = sha.trim();
  const shaInvalid = shaTrim !== '' && !SHA256_HEX.test(shaTrim);
  const shaMissing = externalUrl && shaTrim === '';
  const fileRead = !!file?.read;
  const hasSource = mode === 'upload' ? fileRead : url.trim() !== '';
  const hasInstallable = isMultiPart || effectiveUrl !== '';
  const ready = hasInstallable && pkg.trim() !== '' && !shaInvalid && !shaMissing;
  const step = savedAppId ? 3 : !hasSource ? 0 : ready ? 2 : 1;
  const hostFailed = mode === 'upload' && fileRead && !bundle && !hostedUrl;
  /** Still sending the file: shows its percentage, and Cancel. Once sent, the server reads it and can't be stopped. */
  const sending = uploading && (progress ?? 0) < 1;
  const problems: Problem[] = [];
  if (mode === 'upload' && !fileRead) problems.push('file');
  else {
    if (!hasInstallable) problems.push(mode === 'upload' ? 'host' : 'url');
    if (!pkg.trim()) problems.push('pkg');
    if (shaInvalid || shaMissing) problems.push('sha');
  }
  const shows = (p: Problem) => tried && problems.includes(p);

  /** Shows what each field is missing and moves focus to the first; true when there is nothing missing. */
  function check(): boolean {
    flushSync(() => {
      setTried(true);
      setShaTouched(true);
    });
    const first = problems[0];
    if (!first) return true;
    const target = { file: fileButton, host: useLinkButton, url: linkInput, pkg: pkgInput, sha: shaInput }[first];
    target.current?.focus();
    return false;
  }

  function resetFileState() {
    setSavedAppId(undefined);
    setHostedUrl('');
    setBundle(null);
    setFile(null);
    setPkgFromFile(false);
  }

  function switchMode(next: Mode) {
    if (next === mode) return;
    manualSave.current?.abort();
    if (next === 'link') {
      // Keep what the file told us; a hosted single APK keeps its link (and its library entry).
      // A file MDMesh read but couldn't host also keeps its details: the admin links to the same APK instead.
      const keepLink = !bundle && hostedUrl !== '';
      setUrl(keepLink ? hostedUrl : '');
      if (!keepLink) {
        setSavedAppId(undefined);
        setVersion('');
        if (!hostFailed) {
          setName('');
          setPkg('');
          setVc('');
        }
      }
      setBundle(null);
      setFile(null);
      setPkgFromFile(false);
    } else {
      resetFileState();
      setName('');
      setPkg('');
      setVc('');
      setUrl('');
      setSha('');
      setShaTouched(false);
      setVersion('');
    }
    setTried(false);
    setMode(next);
  }

  /** Starts an upload: its signal, and progress shown from 0. */
  function startUpload(f: File) {
    uploads.retry();
    manualSave.current?.abort();
    upload.current?.abort();
    upload.current = new AbortController();
    setTried(false);
    setUploading(true);
    setProgress(undefined);
    setFile({ name: f.name, size: f.size, read: false });
    return { onProgress: setProgress, signal: upload.current.signal };
  }

  /** Ends the upload `signal` belongs to, unless a newer one has replaced it. */
  function endUpload(signal: AbortSignal) {
    if (upload.current?.signal !== signal) return;
    upload.current = null;
    setUploading(false);
    setProgress(undefined);
  }

  /**
   * Look up an existing Library entry after a concurrent `error.duplicate.application` refusal.
   * Non-master tenants only match tenant-owned entries; a super-admin on the master customer may also match a
   * master `commonApplication` entry.
   */
  async function findExistingAfterDuplicate(targetPkg: string): Promise<Application | undefined> {
    const tenantApp = await findCustomerAppByPkg(targetPkg).catch(() => undefined);
    if (tenantApp?.id) return tenantApp;
    if (!user?.superAdmin) return undefined;
    const all = await listApplications(targetPkg).catch(() => []);
    if (!Array.isArray(all)) return undefined;
    const trimmed = targetPkg.trim();
    return all.find(
      (a) => a.pkg === trimmed && a.commonApplication && !a.system && (a.type ?? 'app') === 'app',
    );
  }

  /**
   * Register an uploaded APK, split bundle, or link in the Library. If the tenant already has a Library entry for
   * `entry.pkg`, adds or updates a version via `PUT /private/applications/versions` instead of failing with a
   * duplicate-application error; otherwise creates a new Library app via `PUT /private/applications/android`.
   */
  async function registerInLibrary(
    entry: LibraryEntryInput,
    { source, splitCount, signal }: { source: RegisterSource; splitCount?: number; signal?: AbortSignal },
  ): Promise<number | undefined> {
    const addVersionToExisting = async (existing: Application): Promise<number | undefined> => {
      if (!canEditVersions) {
        toast.push(
          'warn',
          intl.formatMessage(
            source === 'manual' && mode === 'link'
              ? messages.versionNoPermissionLinkTitle
              : messages.versionNoPermissionHostedTitle,
          ),
          intl.formatMessage(messages.versionNoPermissionBody),
        );
        return undefined;
      }

      const resolvedVersion =
        entry.version?.trim() ||
        (entry.versionCode !== undefined && Number.isFinite(entry.versionCode) ? String(entry.versionCode) : '1');
      const priorVersions = await getVersions(existing.id).catch(() => null);
      if (signal?.aborted) return undefined;
      const versionExisted: boolean | null = Array.isArray(priorVersions)
        ? priorVersions.some((v) => v.version === resolvedVersion)
        : null;

      try {
        await saveApplicationVersion({
          applicationId: existing.id,
          version: resolvedVersion,
          versionCode: entry.versionCode,
          url: entry.url,
          parts: entry.parts ?? null,
          sha256: entry.sha256,
        });
        if (signal?.aborted) return undefined;
        setSavedAppId(existing.id);
        onLibraryChanged();
        const appName = existing.name || entry.name || entry.pkg;
        const titleMsg =
          versionExisted === true
            ? messages.versionUpdatedTitle
            : versionExisted === false
              ? messages.versionAddedTitle
              : messages.versionSavedTitle;
        const bodyMsg =
          versionExisted === true
            ? messages.versionUpdatedBody
            : versionExisted === false
              ? messages.versionAddedBody
              : messages.versionSavedBody;
        toast.push(
          'ok',
          intl.formatMessage(titleMsg),
          intl.formatMessage(bodyMsg, {
            version: resolvedVersion,
            name: appName,
          }),
        );
        return existing.id;
      } catch (e) {
        if (signal?.aborted) return undefined;
        toast.push(
          'err',
          intl.formatMessage(messages.versionSaveFailedTitle),
          errorText(e) || intl.formatMessage(messages.saveRejected),
        );
        return undefined;
      }
    };

    const existing = await findCustomerAppByPkg(entry.pkg).catch(() => undefined);
    if (signal?.aborted) return undefined;
    if (existing?.id) {
      return addVersionToExisting(existing);
    }

    if (!canAdd) {
      if (source === 'apk') {
        toast.push('ok', intl.formatMessage(messages.apkReadyTitle), intl.formatMessage(messages.apkReadyHosted));
      } else if (source === 'bundle') {
        toast.push(
          'ok',
          intl.formatMessage(messages.bundleReadyTitle),
          intl.formatMessage(messages.bundleReadyHosted, { count: splitCount ?? 1 }),
        );
      } else {
        toast.push(
          'warn',
          intl.formatMessage(messages.noAddPermissionTitle),
          intl.formatMessage(messages.noAddPermissionBody),
        );
      }
      return undefined;
    }

    try {
      const saved = await saveAndroidApplication({
        name: entry.name || entry.pkg,
        pkg: entry.pkg,
        url: entry.url,
        sha256: entry.sha256,
        version: entry.version,
        versionCode: entry.versionCode,
        type: 'app', // applications.type is NOT NULL: send it explicitly so the save can't fail
        parts: entry.parts,
      });
      if (signal?.aborted) return undefined;
      setSavedAppId(saved?.id);
      onLibraryChanged();
      if (source === 'apk') {
        toast.push('ok', intl.formatMessage(messages.apkReadyTitle), intl.formatMessage(messages.apkReadyAdded));
      } else if (source === 'bundle') {
        toast.push(
          'ok',
          intl.formatMessage(messages.bundleReadyTitle),
          intl.formatMessage(messages.bundleReadyAdded, { count: splitCount ?? 1 }),
        );
      } else {
        toast.push(
          'ok',
          intl.formatMessage(messages.addedTitle),
          intl.formatMessage(messages.addedBody, { name: entry.name || entry.pkg }),
        );
      }
      return saved?.id;
    } catch (e) {
      if (signal?.aborted) return undefined;
      if (e instanceof ApiError && e.message === 'error.duplicate.application') {
        const raced = await findExistingAfterDuplicate(entry.pkg);
        if (signal?.aborted) return undefined;
        if (raced?.id) {
          return addVersionToExisting(raced);
        }
      }
      const reason = errorText(e) || intl.formatMessage(messages.saveRejected);
      if (source === 'apk') {
        toast.push('warn', intl.formatMessage(messages.apkReadyTitle), intl.formatMessage(messages.apkReadyNotAdded, { reason }));
      } else if (source === 'bundle') {
        toast.push(
          'warn',
          intl.formatMessage(messages.bundleReadyTitle),
          intl.formatMessage(messages.bundleReadyNotAdded, { count: splitCount ?? 1, reason }),
        );
      } else {
        toast.push('err', intl.formatMessage(messages.addFailedTitle), reason);
      }
      return undefined;
    }
  }

  async function onFile(f: File) {
    setSavedAppId(undefined); // fresh file: drop any prior Library id
    setHostedUrl('');
    setSha('');
    setShaTouched(false);
    if (isBundleName(f.name)) {
      await onBundle(f);
      return;
    }
    if (!f.name.toLowerCase().endsWith('.apk')) {
      setBundle(null);
      setFile({ name: f.name, size: f.size, read: false, error: 'Not an Android app. Choose an .apk or a split bundle.' });
      return;
    }
    setBundle(null);
    const options = startUpload(f);
    try {
      const up = await uploadApk(f, options);
      // Each step checks the upload is still wanted: cancelled, replaced by another file, or the page left.
      if (options.signal.aborted) return;
      const fd = up.fileDetails;
      setVersion(fd?.version ?? ''); // per file: never carry the previous file's version over (#69)
      if (fd) {
        if (fd.name) setName(fd.name);
        if (fd.pkg) setPkg(fd.pkg);
        setPkgFromFile(!!fd.pkg);
        setVc(fd.versionCode ? String(fd.versionCode) : '');
      }
      setFile({ name: f.name, size: f.size, read: true });
      try {
        const committed = await commitUpload(up.serverPath);
        if (options.signal.aborted) return;
        if (committed.url) {
          setUrl(committed.url);
          setHostedUrl(committed.url);
          // Add to the Library (or add a new version to an existing entry) at once so it shows up everywhere
          // (incl. the kiosk app picker), not just this one-off deploy. Non-fatal if it fails.
          if (fd?.pkg && canRegister) {
            await registerInLibrary(
              {
                name: fd.name || fd.pkg,
                pkg: fd.pkg,
                url: committed.url,
                version: fd.version?.trim() || undefined,
                versionCode: fd.versionCode,
              },
              { source: 'apk', signal: options.signal },
            );
          } else {
            toast.push('ok', intl.formatMessage(messages.apkReadyTitle), intl.formatMessage(messages.apkReadyHosted));
          }
        } else {
          toast.push('warn', 'Details extracted', 'Couldn’t host the file — paste a URL to deploy.');
        }
      } catch {
        if (options.signal.aborted) return;
        toast.push('warn', 'Details extracted', 'Couldn’t host the file — paste a URL to deploy.');
      }
    } catch (e) {
      if (upload.current?.signal !== options.signal) return;
      if (!options.signal.aborted) uploads.fail('Upload failed', errorText(e));
      setFile(null);
    } finally {
      endUpload(options.signal);
    }
  }

  // Split bundles (.xapk/.apks/.apkm/.zip): the server unpacks and hosts every part. There's no single URL, so we
  // hold the parts and deploy them together.
  async function onBundle(f: File) {
    const options = startUpload(f);
    try {
      const b = await uploadBundle(f, options);
      // The server hosts a bundle's parts as it unpacks them; leaving now only stops the library entry.
      if (options.signal.aborted) return;
      setBundle(b);
      setUrl('');
      setSha('');
      if (b.name) setName(b.name);
      if (b.packageName) setPkg(b.packageName);
      setPkgFromFile(!!b.packageName);
      const ver = b.version || String(b.versionCode); // applicationVersions.version is NOT NULL
      setVersion(ver);
      setVc(b.versionCode ? String(b.versionCode) : '');
      setFile({ name: f.name, size: f.size, read: true });
      // Register in the Library (or add a new version to an existing entry) so it shows in the config picker and is
      // assignable to a configuration. A single-part bundle (a universal.apk .apks) is an ordinary single-URL app;
      // a multi-part bundle stores its parts as a JSON string on the version.
      if (b.packageName && canRegister) {
        const single = b.parts.length === 1;
        await registerInLibrary(
          {
            name: b.name || b.packageName,
            pkg: b.packageName,
            version: ver,
            versionCode: b.versionCode,
            url: single ? b.parts[0].url : undefined,
            sha256: single && b.parts[0].sha256 ? b.parts[0].sha256 : undefined,
            parts: single
              ? undefined
              : JSON.stringify(b.parts.map((p) => ({ url: p.url, sha256: p.sha256, name: p.name }))),
          },
          { source: 'bundle', splitCount: b.parts.length, signal: options.signal },
        );
      } else {
        toast.push(
          'ok',
          intl.formatMessage(messages.bundleReadyTitle),
          intl.formatMessage(messages.bundleReadyHosted, { count: b.parts.length }),
        );
      }
    } catch (e) {
      if (upload.current?.signal !== options.signal) return;
      if (!options.signal.aborted) uploads.fail('Bundle upload failed', bundleErrorText(e));
      setFile(null);
    } finally {
      endUpload(options.signal);
    }
  }

  /** The hash to send, once check() passed: none for a hosted file or a bundle. */
  const checkedSha = isMultiPart || !shaTrim ? undefined : shaTrim.toLowerCase();

  /** The deploy subject for the form. */
  function subjectFor(applicationId: number | undefined): DeploySubject {
    if (bundle) {
      return {
        label: name.trim() || bundle.name || 'Split bundle',
        packageName: pkg.trim() || bundle.packageName,
        url: '', // no single URL for a bundle; parts carry the hosted splits
        versionCode: vc ? Number(vc) : bundle.versionCode,
        versionName: version.trim() || bundle.version || undefined,
        parts: bundle.parts.map((p) => ({ url: p.url, sha256: p.sha256 })),
        applicationId,
      };
    }
    return {
      label: name.trim() || 'Custom APK',
      packageName: pkg.trim(),
      url: effectiveUrl,
      versionCode: vc ? Number(vc) : undefined,
      versionName: version.trim() || undefined,
      sha256: checkedSha,
      applicationId, // present once the APK is in the Library: enables "Add to a configuration"
    };
  }

  // The manual path for links, and the retry for a failed automatic registration. Never creates a second Library
  // row after the upload has already supplied an id. Distinguishes an aborted save from a completed one so callers
  // (like addAndDeploy) never proceed after navigation or a mode/file switch.
  async function saveToLibrary(): Promise<{ status: 'aborted' } | { status: 'done'; id?: number }> {
    if (savedAppId) return { status: 'done', id: savedAppId };
    if (!check()) return { status: 'done', id: undefined };
    manualSave.current?.abort();
    const controller = new AbortController();
    manualSave.current = controller;
    setSavingToLibrary(true);
    try {
      const parsedVc = vc.trim() ? Number(vc) : undefined;
      const versionCode = parsedVc !== undefined && Number.isFinite(parsedVc) ? parsedVc : undefined;
      const singleBundleSha =
        mode === 'upload' && bundle && bundle.parts.length === 1 && bundle.parts[0].sha256
          ? bundle.parts[0].sha256
          : undefined;
      const id = await registerInLibrary(
        {
          name: name.trim() || pkg.trim(),
          pkg: pkg.trim(),
          url: isMultiPart ? undefined : effectiveUrl,
          sha256: checkedSha ?? singleBundleSha,
          version: version.trim() || undefined,
          versionCode,
          parts:
            isMultiPart && bundle
              ? JSON.stringify(bundle.parts.map((p) => ({ url: p.url, sha256: p.sha256, name: p.name })))
              : undefined,
        },
        { source: 'manual', signal: controller.signal },
      );
      if (controller.signal.aborted) return { status: 'aborted' };
      return { status: 'done', id };
    } finally {
      if (manualSave.current === controller) {
        manualSave.current = null;
        setSavingToLibrary(false);
      }
    }
  }

  async function addAndDeploy() {
    if (!check()) return;
    if (savedAppId) {
      onDeploy?.(subjectFor(savedAppId));
      return;
    }
    // Not in the library yet: add it first, if the role may. Without it, the dialog still opens for pushing to devices.
    if (!canRegister) {
      onDeploy?.(subjectFor(undefined));
      return;
    }
    const result = await saveToLibrary();
    if (result.status === 'aborted') return;
    onDeploy?.(subjectFor(result.id));
  }

  // Also where a click on Add or Deploy with a file it couldn't read moves focus (`fileButton`), pointing at the reason.
  const chooseAnother = (choose: () => void, describedBy?: string) => (
    <Button ref={fileButton} size="md" disabled={uploading} aria-describedby={describedBy} onClick={choose}>
      Choose another file
    </Button>
  );

  const fileDetail = file
    ? [
        'Read successfully',
        bundle ? `split bundle with ${bundle.parts.length} part${bundle.parts.length === 1 ? '' : 's'}` : 'APK',
        formatBytes(file.size),
      ]
        .filter(Boolean)
        .join(' · ')
    : '';

  const versionText = [version, vc ? `(code ${vc})` : ''].filter(Boolean).join(' ') || '—';
  const saved = !!savedAppId;
  // Missing details don't disable these: a click says what is missing, under the field (check()).
  const addDisabled = uploading || saved;
  const deployDisabled = uploading || savingToLibrary;

  return (
    <>
      <div className="v2-apps-toolbar">{tabs}</div>

      <Grid className="v2-apps-custom">
        <GridCell span={8}>
          <Card as="section" gap={16} className="v2-apps-custom__main" aria-labelledby={headId}>
            <CardHeader
              titleId={headId}
              title="Add your own app"
              className="v2-apps-custom__head"
              actions={<Stepper steps={['File', 'Check details', 'Add']} current={step} />}
            />

            {canUpload ? (
              <Segmented<Mode>
                aria-label="Where the app comes from"
                className="v2-apps-custom__mode"
                value={mode}
                onChange={switchMode}
                disabled={uploading || savingToLibrary}
                options={[
                  { value: 'upload', label: 'Upload a file' },
                  { value: 'link', label: 'Use a link' },
                ]}
              />
            ) : null}

            {mode === 'upload' ? (
              <>
                <FileDropZone
                  accept={FILE_ACCEPT}
                  onFile={(f) => void onFile(f)}
                  busy={uploading}
                  busyLabel={intl.formatMessage(sending ? messages.uploading : messages.reading, {
                    name: file?.name ?? '',
                  })}
                  progress={sending ? progress : undefined}
                  onCancel={sending ? () => upload.current?.abort() : undefined}
                  error={shows('file') ? intl.formatMessage(messages.needFile) : undefined}
                  buttonRef={fileButton}
                  title="Drop an APK or a split bundle here, or choose one"
                  hint="MDMesh reads the package name, version and checksum from the file."
                  buttonLabel="Choose a file"
                  result={
                    file
                      ? (choose) =>
                          file.error ? (
                            <FileReadPanel
                              tone="alert"
                              name={file.name}
                              detail={file.error}
                              detailId={fileErrorId}
                              action={chooseAnother(choose, fileErrorId)}
                            />
                          ) : (
                            <FileReadPanel name={file.name} detail={fileDetail} action={chooseAnother(choose)} />
                          )
                      : undefined
                  }
                />
                {hostFailed ? (
                  <Callout tone="warn" icon={<IconWarning size={16} />}>
                    <span className="v2-apps-calloutline">
                      MDMesh read the file but couldn’t host it. Use a link to the APK to deploy it.
                      <Button ref={useLinkButton} size="sm" onClick={() => switchMode('link')}>
                        Use a link
                      </Button>
                    </span>
                  </Callout>
                ) : null}
              </>
            ) : null}

            {mode === 'link' || fileRead ? (
              <div className="v2-apps-custom__fields">
                {mode === 'link' ? (
                  <Field
                    className="v2-apps-custom__wide"
                    label="Link to the APK"
                    help="Devices download the file from this address, so it must be reachable from them."
                    error={shows('url') ? intl.formatMessage(messages.needLink) : undefined}
                  >
                    <Input
                      ref={linkInput}
                      type="url"
                      value={url}
                      placeholder="https://…/app.apk"
                      onChange={(e) => {
                        setUrl(e.target.value);
                        setVersion(''); // a hand-typed URL isn't the analysed file any more (#69)
                        if (savedAppId && e.target.value.trim() !== hostedUrl) setSavedAppId(undefined);
                      }}
                    />
                  </Field>
                ) : null}
                <Field label="Display name" help={saved ? 'In the library under this name.' : 'What admins see in MDMesh.'}>
                  <Input value={name} readOnly={saved} onChange={(e) => setName(e.target.value)} placeholder={pkg || 'Optional'} />
                </Field>
                <Field
                  label="Package name"
                  help={pkgFromFile ? 'Read from the file.' : 'Required, e.g. com.example.app.'}
                  error={shows('pkg') ? intl.formatMessage(messages.needPackage) : undefined}
                >
                  <Input
                    ref={pkgInput}
                    mono
                    value={pkg}
                    readOnly={pkgFromFile || saved}
                    onChange={(e) => setPkg(e.target.value)}
                    placeholder="com.example.app"
                    spellCheck={false}
                  />
                </Field>
                {mode === 'upload' ? (
                  <Field label="Version" help="Read from the file.">
                    <Input mono value={versionText} readOnly />
                  </Field>
                ) : (
                  <Field label="Version code" help="Optional. The versionCode from the app’s manifest.">
                    <Input mono type="number" inputMode="numeric" value={vc} readOnly={saved} onChange={(e) => setVc(e.target.value)} />
                  </Field>
                )}
                {mode === 'upload' ? (
                  <Field
                    label="SHA-256 checksum"
                    helpTone="ok"
                    help={bundle ? '✓ Worked out for each part of the bundle.' : '✓ Worked out by MDMesh, which hosts the file.'}
                  >
                    <Input
                      value={bundle ? `${bundle.parts.length} part${bundle.parts.length === 1 ? '' : 's'}, one checksum each` : 'Worked out by MDMesh'}
                      readOnly
                    />
                  </Field>
                ) : (
                  <Field
                    label="SHA-256 checksum"
                    help={
                      externalUrl
                        ? 'Required: devices check the download against it. 64 hex characters.'
                        : effectiveUrl
                          ? 'Not needed: MDMesh hosts this file and works it out itself.'
                          : '64 hex characters. Devices check the download against it.'
                    }
                    error={
                      shaTouched && shaInvalid
                        ? 'Enter the SHA-256 as 64 hex characters (0-9, a-f).'
                        : shaTouched && shaMissing
                          ? 'Enter the checksum, or upload the file instead.'
                          : undefined
                    }
                  >
                    <Input
                      ref={shaInput}
                      mono
                      value={sha}
                      readOnly={saved}
                      onChange={(e) => setSha(e.target.value)}
                      onBlur={() => shaTrim !== '' && setShaTouched(true)}
                      autoComplete="off"
                      spellCheck={false}
                    />
                  </Field>
                )}
              </div>
            ) : null}

            <div className="v2-apps-custom__foot">
              {canRegister ? (
                <Button
                  size="lg"
                  variant="primary"
                  icon={saved ? <IconCheck size={16} /> : <IconPlus size={16} />}
                  disabled={addDisabled}
                  pending={savingToLibrary}
                  pendingLabel="Adding"
                  onClick={() => void saveToLibrary()}
                >
                  {saved ? 'In library' : 'Add to library'}
                </Button>
              ) : null}
              {onDeploy ? (
                <Button size="lg" icon={<IconDownload size={16} />} disabled={deployDisabled} onClick={() => void addAndDeploy()}>
                  {saved || !canRegister ? 'Deploy' : 'Add and deploy'}
                </Button>
              ) : null}
              <span className="v2-apps-custom__hint">
                {intl.formatMessage(saved ? messages.hintSaved : messages.hintUnsaved)}
              </span>
            </div>
          </Card>
        </GridCell>

        <GridCell span={4}>
          <aside className="v2-apps-custom__side" aria-label="Help">
            <Card gap={12}>
              <CardHeader title="Files MDMesh can read" />
              <div className="v2-apps-sidecard__exts">
                {FILE_EXTS.map((e) => (
                  <Badge key={e} tone="neutral" size="md" square mono>
                    {e}
                  </Badge>
                ))}
              </div>
              <p className="v2-apps-sidecard__text">Split bundles are unpacked on the server. Devices install every part together.</p>
            </Card>
            <Card gap={12}>
              <CardHeader title="Using a link" />
              <p className="v2-apps-sidecard__text">
                Devices download the file themselves. You’ll need its SHA-256 checksum so they can check the download wasn’t
                changed.
              </p>
            </Card>
            <Card gap={12}>
              <CardHeader title="Need an APK?" />
              <p className="v2-apps-sidecard__text">
                Search a mirror for the package name. Only use files whose signature matches the developer’s.
              </p>
              <Input
                size="sm"
                aria-label="Search a mirror for"
                placeholder={pkg || 'App or package name'}
                value={query}
                onChange={(e) => setQuery(e.target.value)}
              />
              <div className="v2-apps-sidecard__links">
                {EXT_SOURCES.map((s) => (
                  <ButtonAnchor
                    key={s.label}
                    size="sm"
                    href={s.url + encodeURIComponent(query.trim() || pkg.trim())}
                    target="_blank"
                    rel="noopener noreferrer"
                  >
                    {s.label} ↗
                  </ButtonAnchor>
                ))}
              </div>
            </Card>
          </aside>
        </GridCell>
      </Grid>
    </>
  );
}
