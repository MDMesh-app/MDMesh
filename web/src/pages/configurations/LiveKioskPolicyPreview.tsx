import { useMemo, useState, type CSSProperties } from 'react';
import { defineMessages, useIntl, type NoMessageValues } from 'react-intl';
import { browserMeasure, KIOSK_FONT, launcherLayout } from '../../data/kioskLauncherLayout';
import { DEFAULT_FOCAL, placement, toHex, type Box, type FitMode, type FocalPoint, type KioskColours } from '../../data/kioskScrim';
import { iconLetter } from '../../data/kioskLabelLines';
import { readNormalizedKioskTitle } from '../../data/organizationPolicy';
import type { Configuration } from '../../api/configurations';
import { Button, IconLock, IconSync, Segmented } from '../../ui';
import { cx } from '../../ui/cx';
import './LiveKioskPolicyPreview.css';

type DeviceShape = 'phone' | 'tablet';
type Orientation = 'portrait' | 'landscape';

const previewMessages = defineMessages<
  Record<
    | 'phone'
    | 'tablet'
    | 'portrait'
    | 'landscape'
    | 'regionLabel'
    | 'title'
    | 'subtitle'
    | 'hardwareLabel'
    | 'rotate'
    | 'wifi'
    | 'pinnedFallbackLetter'
    | 'pinnedSub'
    | 'emptyGridHint'
    | 'exitKiosk'
    | 'kioskOffTitle'
    | 'kioskOffSub'
    | 'captionTapExit'
    | 'captionKioskOff'
    | 'policyLauncher'
    | 'policyKioskOff'
    | 'policyTitle'
    | 'policyTitleDefault'
    | 'policyTitleHidden'
    | 'policyTitleUnused'
    | 'policyEmptyGrid'
    | 'policyExitPath'
    | 'policyExitButtonPin'
    | 'policyExitButton'
    | 'policyExitTapPin'
    | 'policyExitConsoleOnly'
    | 'policyStatusBar'
    | 'policyStatusShade'
    | 'policyStatusNoShade'
    | 'policyStatusHidden'
    | 'policyNavigation'
    | 'policyNavHomeRecents'
    | 'policyNavHomeOnly'
    | 'policyNavLocked'
    | 'policyButtons'
    | 'policyButtonsBoth'
    | 'policyButtonsPower'
    | 'policyButtonsVolume'
    | 'policyButtonsUnlocked'
    | 'policyLockScreen'
    | 'policyAllowed'
    | 'policySuppressed'
    | 'restrictionsTitle'
    | 'restrictionSafeBoot'
    | 'restrictionFactoryReset'
    | 'restrictionScreenshots'
    | 'restrictionCamera'
    | 'restrictionUsb'
    | 'restrictionWifi'
    | 'restrictionBluetooth',
    NoMessageValues
  > & {
    policyPinned: { app: string };
    policyGridCount: { count: number };
  }
>({
  phone: { id: 'configs.livePreview.shape.phone', defaultMessage: 'Phone' },
  tablet: { id: 'configs.livePreview.shape.tablet', defaultMessage: 'Tablet' },
  portrait: { id: 'configs.livePreview.orientation.portrait', defaultMessage: 'portrait' },
  landscape: { id: 'configs.livePreview.orientation.landscape', defaultMessage: 'landscape' },
  regionLabel: { id: 'configs.livePreview.label', defaultMessage: 'Live kiosk and policy preview' },
  title: { id: 'configs.livePreview.title', defaultMessage: 'Live device preview' },
  subtitle: {
    id: 'configs.livePreview.subtitle',
    defaultMessage: 'Updates in real time as you toggle kiosk rules, colors, and restrictions.',
  },
  hardwareLabel: { id: 'configs.livePreview.hardwareLabel', defaultMessage: 'Preview hardware' },
  rotate: { id: 'configs.livePreview.rotate', defaultMessage: 'Rotate' },
  wifi: { id: 'configs.livePreview.statusBar.wifi', defaultMessage: 'Wi-Fi' },
  pinnedFallbackLetter: { id: 'configs.livePreview.pinned.fallbackLetter', defaultMessage: 'A' },
  pinnedSub: { id: 'configs.livePreview.pinned.sub', defaultMessage: 'Pinned full-screen' },
  emptyGridHint: {
    id: 'configs.livePreview.emptyGridHint',
    defaultMessage: 'Assign apps to populate kiosk launcher',
  },
  exitKiosk: { id: 'configs.livePreview.exitKiosk', defaultMessage: 'Exit kiosk' },
  kioskOffTitle: { id: 'configs.livePreview.kioskOff.title', defaultMessage: 'Kiosk mode is off' },
  kioskOffSub: {
    id: 'configs.livePreview.kioskOff.sub',
    defaultMessage: 'Devices use their own launcher. Kiosk title and appearance apply only while kiosk mode is on.',
  },
  captionTapExit: { id: 'configs.livePreview.caption.tapExit', defaultMessage: ' · 7-tap top-right to exit' },
  captionKioskOff: { id: 'configs.livePreview.caption.kioskOff', defaultMessage: ' · Kiosk mode off' },
  policyLauncher: { id: 'configs.livePreview.policy.launcher', defaultMessage: 'Launcher' },
  policyKioskOff: { id: 'configs.livePreview.policy.kioskOff', defaultMessage: 'Kiosk off' },
  policyTitle: { id: 'configs.livePreview.policy.title', defaultMessage: 'Header title' },
  policyTitleDefault: { id: 'configs.livePreview.policy.titleDefault', defaultMessage: 'Default (MDMesh Kiosk)' },
  policyTitleHidden: { id: 'configs.livePreview.policy.titleHidden', defaultMessage: 'Hidden' },
  policyTitleUnused: { id: 'configs.livePreview.policy.titleUnused', defaultMessage: 'Not applied (kiosk off)' },
  policyPinned: { id: 'configs.livePreview.policy.pinned', defaultMessage: 'Pinned: {app}' },
  policyGridCount: {
    id: 'configs.livePreview.policy.gridCount',
    defaultMessage: '{count, plural, one {# app} other {# apps}} in grid',
  },
  policyEmptyGrid: { id: 'configs.livePreview.policy.emptyGrid', defaultMessage: 'Empty grid' },
  policyExitPath: { id: 'configs.livePreview.policy.exitPath', defaultMessage: 'Exit path' },
  policyExitButtonPin: { id: 'configs.livePreview.policy.exitButtonPin', defaultMessage: 'Button + PIN' },
  policyExitButton: { id: 'configs.livePreview.policy.exitButton', defaultMessage: 'Visible button' },
  policyExitTapPin: { id: 'configs.livePreview.policy.exitTapPin', defaultMessage: '7-tap + PIN' },
  policyExitConsoleOnly: { id: 'configs.livePreview.policy.exitConsoleOnly', defaultMessage: 'Console only' },
  policyStatusBar: { id: 'configs.livePreview.policy.statusBar', defaultMessage: 'Status bar' },
  policyStatusShade: { id: 'configs.livePreview.policy.statusShade', defaultMessage: 'Shown + shade' },
  policyStatusNoShade: { id: 'configs.livePreview.policy.statusNoShade', defaultMessage: 'Shown, shade off' },
  policyStatusHidden: { id: 'configs.livePreview.policy.statusHidden', defaultMessage: 'Hidden' },
  policyNavigation: { id: 'configs.livePreview.policy.navigation', defaultMessage: 'Navigation' },
  policyNavHomeRecents: { id: 'configs.livePreview.policy.navHomeRecents', defaultMessage: 'Home + Recents' },
  policyNavHomeOnly: { id: 'configs.livePreview.policy.navHomeOnly', defaultMessage: 'Home only' },
  policyNavLocked: { id: 'configs.livePreview.policy.navLocked', defaultMessage: 'Locked' },
  policyButtons: { id: 'configs.livePreview.policy.buttons', defaultMessage: 'Buttons' },
  policyButtonsBoth: { id: 'configs.livePreview.policy.buttonsBoth', defaultMessage: 'Power & Vol locked' },
  policyButtonsPower: { id: 'configs.livePreview.policy.buttonsPower', defaultMessage: 'Power locked' },
  policyButtonsVolume: { id: 'configs.livePreview.policy.buttonsVolume', defaultMessage: 'Volume muted' },
  policyButtonsUnlocked: { id: 'configs.livePreview.policy.buttonsUnlocked', defaultMessage: 'Unlocked' },
  policyLockScreen: { id: 'configs.livePreview.policy.lockScreen', defaultMessage: 'Lock screen' },
  policyAllowed: { id: 'configs.livePreview.policy.allowed', defaultMessage: 'Allowed' },
  policySuppressed: { id: 'configs.livePreview.policy.suppressed', defaultMessage: 'Suppressed' },
  restrictionsTitle: { id: 'configs.livePreview.restrictions.title', defaultMessage: 'Active device restrictions' },
  restrictionSafeBoot: { id: 'configs.livePreview.restrictions.safeBoot', defaultMessage: 'Safe Mode blocked' },
  restrictionFactoryReset: { id: 'configs.livePreview.restrictions.factoryReset', defaultMessage: 'Factory reset blocked' },
  restrictionScreenshots: { id: 'configs.livePreview.restrictions.screenshots', defaultMessage: 'Screenshots blocked' },
  restrictionCamera: { id: 'configs.livePreview.restrictions.camera', defaultMessage: 'Camera blocked' },
  restrictionUsb: { id: 'configs.livePreview.restrictions.usb', defaultMessage: 'USB blocked' },
  restrictionWifi: { id: 'configs.livePreview.restrictions.wifi', defaultMessage: 'Wi-Fi settings locked' },
  restrictionBluetooth: { id: 'configs.livePreview.restrictions.bluetooth', defaultMessage: 'Bluetooth blocked' },
});

const SHAPES: Record<DeviceShape, { short: number; long: number }> = {
  phone: { short: 360, long: 740 },
  tablet: { short: 768, long: 1024 },
};

const HARDWARE_VARS = {
  '--lk-bezel-fill': '#14171d',
  '--lk-bezel-edge': 'rgba(255, 255, 255, 0.14)',
  '--lk-btn-off': '#2a303c',
  '--lk-btn-locked': '#d64545',
  '--lk-camera': '#060709',
  '--lk-statusbar-bg': 'rgba(0, 0, 0, 0.28)',
  '--lk-navbar-bg': 'rgba(0, 0, 0, 0.34)',
  '--lk-font-device': KIOSK_FONT,
} as CSSProperties;

const px = (b: Box, s: number): CSSProperties => ({
  left: b.x * s,
  top: b.y * s,
  width: b.w * s,
  height: b.h * s,
});

export interface LiveKioskPolicyPreviewProps {
  draft: Configuration;
  colours: KioskColours;
  appNames: readonly string[];
  pinned?: string | null;
  image?: { src: string; width: number; height: number; fit: FitMode; focal: FocalPoint } | null;
}

interface PolicyBadge {
  key: string;
  label: string;
  state: string;
  tone: 'locked' | 'open' | 'neutral';
}

/**
 * Interactive Live Kiosk & Policy Preview (#6): always available while Kiosk mode is on (with or without a wallpaper),
 * rendering an accurate live Android device frame (status bar, nav bar, hardware button locks, pinned app or launcher
 * grid, exit button, background color/image) beside a real-time enforced policy posture summary.
 */
export function LiveKioskPolicyPreview({ draft, colours, appNames, pinned, image }: LiveKioskPolicyPreviewProps) {
  const intl = useIntl();
  const [shape, setShape] = useState<DeviceShape>('phone');
  const [orientation, setOrientation] = useState<Orientation>('portrait');

  const win = useMemo(() => {
    const d = SHAPES[shape];
    return orientation === 'portrait' ? { w: d.short, h: d.long } : { w: d.long, h: d.short };
  }, [shape, orientation]);

  const maxH = orientation === 'portrait' ? 400 : 250;
  const maxW = orientation === 'portrait' ? 230 : 380;
  const scale = Math.min(maxW / win.w, maxH / win.h);

  const kioskOn = draft.kioskMode !== false;
  const customTitle = readNormalizedKioskTitle(draft);
  const exitVisible = draft.kioskExit === true;
  const systemInfo = draft.kioskSystemInfo === true;
  const notifications = draft.kioskNotifications === true && draft.kioskHome === true;
  const homeAllowed = draft.kioskHome === true;
  const recentsAllowed = draft.kioskRecents === true && homeAllowed;
  const powerLocked = kioskOn && draft.kioskLockButtons === true;
  const volumeLocked = kioskOn && draft.kioskLockVolume === true;
  const keyguardAllowed = draft.kioskKeyguard === true;
  const hasPin = typeof draft.password === 'string' && draft.password.trim().length > 0;
  const isPinned = kioskOn && pinned != null;

  const measureFn = useMemo(() => browserMeasure(KIOSK_FONT), []);
  const layout = useMemo(
    () =>
      launcherLayout(win, isPinned ? [] : [...appNames], {
        iconSize: draft.iconSize as string | undefined,
        exitVisible: exitVisible && !isPinned,
        title: customTitle,
      }, measureFn),
    [win, isPinned, appNames, draft.iconSize, exitVisible, customTitle, measureFn],
  );

  const placedImg = useMemo(() => {
    if (!image) return null;
    const p = placement(image.width, image.height, win.w, win.h, image.fit, image.focal ?? DEFAULT_FOCAL);
    return { x: p.x, y: p.y, w: p.w, h: p.h };
  }, [image, win]);

  const screenW = win.w * scale;
  const screenH = win.h * scale;
  const screenStyle = {
    width: screenW,
    height: screenH,
    '--kbg-bg': toHex(colours.background),
    '--kbg-text': toHex(colours.text),
  } as CSSProperties;

  const policies = useMemo<PolicyBadge[]>(() => {
    if (!kioskOn) {
      return [
        {
          key: 'mode',
          label: intl.formatMessage(previewMessages.policyLauncher),
          state: intl.formatMessage(previewMessages.policyKioskOff),
          tone: 'neutral',
        },
        {
          key: 'title',
          label: intl.formatMessage(previewMessages.policyTitle),
          state: intl.formatMessage(previewMessages.policyTitleUnused),
          tone: 'neutral',
        },
      ];
    }
    const items: PolicyBadge[] = [
      {
        key: 'mode',
        label: intl.formatMessage(previewMessages.policyLauncher),
        state: isPinned
          ? intl.formatMessage(previewMessages.policyPinned, { app: pinned })
          : appNames.length
            ? intl.formatMessage(previewMessages.policyGridCount, { count: appNames.length })
            : intl.formatMessage(previewMessages.policyEmptyGrid),
        tone: 'neutral',
      },
      {
        key: 'title',
        label: intl.formatMessage(previewMessages.policyTitle),
        state:
          customTitle === ''
            ? intl.formatMessage(previewMessages.policyTitleHidden)
            : (customTitle ?? intl.formatMessage(previewMessages.policyTitleDefault)),
        tone: 'neutral',
      },
      {
        key: 'exit',
        label: intl.formatMessage(previewMessages.policyExitPath),
        state: intl.formatMessage(
          exitVisible
            ? hasPin
              ? previewMessages.policyExitButtonPin
              : previewMessages.policyExitButton
            : hasPin
              ? previewMessages.policyExitTapPin
              : previewMessages.policyExitConsoleOnly,
        ),
        tone: exitVisible ? 'open' : 'locked',
      },
      {
        key: 'status',
        label: intl.formatMessage(previewMessages.policyStatusBar),
        state: intl.formatMessage(
          systemInfo
            ? notifications
              ? previewMessages.policyStatusShade
              : previewMessages.policyStatusNoShade
            : previewMessages.policyStatusHidden,
        ),
        tone: systemInfo ? 'open' : 'locked',
      },
      {
        key: 'nav',
        label: intl.formatMessage(previewMessages.policyNavigation),
        state: intl.formatMessage(
          homeAllowed
            ? recentsAllowed
              ? previewMessages.policyNavHomeRecents
              : previewMessages.policyNavHomeOnly
            : previewMessages.policyNavLocked,
        ),
        tone: homeAllowed ? 'open' : 'locked',
      },
      {
        key: 'hardware',
        label: intl.formatMessage(previewMessages.policyButtons),
        state: intl.formatMessage(
          powerLocked && volumeLocked
            ? previewMessages.policyButtonsBoth
            : powerLocked
              ? previewMessages.policyButtonsPower
              : volumeLocked
                ? previewMessages.policyButtonsVolume
                : previewMessages.policyButtonsUnlocked,
        ),
        tone: powerLocked || volumeLocked ? 'locked' : 'open',
      },
      {
        key: 'lockscreen',
        label: intl.formatMessage(previewMessages.policyLockScreen),
        state: intl.formatMessage(keyguardAllowed ? previewMessages.policyAllowed : previewMessages.policySuppressed),
        tone: keyguardAllowed ? 'open' : 'locked',
      },
    ];
    return items;
  }, [
    intl,
    kioskOn,
    customTitle,
    isPinned,
    pinned,
    appNames.length,
    exitVisible,
    hasPin,
    systemInfo,
    notifications,
    homeAllowed,
    recentsAllowed,
    powerLocked,
    volumeLocked,
    keyguardAllowed,
  ]);

  const restrictions = useMemo(() => {
    const tags: string[] = [];
    if (draft.disableSafeBoot !== false) tags.push(intl.formatMessage(previewMessages.restrictionSafeBoot));
    if (draft.disableFactoryReset === true) tags.push(intl.formatMessage(previewMessages.restrictionFactoryReset));
    if (draft.disableScreenshots === true) tags.push(intl.formatMessage(previewMessages.restrictionScreenshots));
    if (draft.camera === false) tags.push(intl.formatMessage(previewMessages.restrictionCamera));
    if (draft.usbStorage === false) tags.push(intl.formatMessage(previewMessages.restrictionUsb));
    if (draft.wifi === false) tags.push(intl.formatMessage(previewMessages.restrictionWifi));
    if (draft.bluetooth === false) tags.push(intl.formatMessage(previewMessages.restrictionBluetooth));
    return tags;
  }, [draft, intl]);

  const statusH = Math.max(16, Math.round(24 * scale));
  const navH = Math.max(18, Math.round(32 * scale));
  const topInset = systemInfo ? statusH : 0;
  const bottomInset = homeAllowed || recentsAllowed ? navH : 0;
  const headerFont = layout.header ? Math.max(9, Math.round(layout.header.size * scale * 10) / 10) : 0;
  const headerLH = layout.header ? Math.max(Math.ceil(headerFont * 1.25), Math.round(layout.header.h * scale)) : 0;
  const headerLeft = layout.header ? Math.max(6, layout.header.x * scale) : 0;
  const headerTop = layout.header ? Math.max(layout.header.y * scale, topInset + 4) : 0;
  const labelFont = Math.max(7, layout.labelSize * scale);
  const labelLH = Math.max(Math.ceil(labelFont * 1.3), Math.round(layout.labelLineHeight * scale));
  const exitFont = layout.exit ? Math.max(8, Math.round(layout.exit.size * scale * 10) / 10) : 0;
  const exitH = layout.exit ? Math.max(Math.ceil(exitFont + 10), Math.round(layout.exit.button.h * scale)) : 0;
  const exitBottom = layout.exit
    ? Math.max(Math.round((win.h - (layout.exit.button.y + layout.exit.button.h)) * scale), bottomInset + 8)
    : 0;
  // Reserve the app grid strictly between the header (if shown) and the Exit button / navbar so shifted rows never collide.
  const appsTop = layout.header ? headerTop + headerLH + 4 : topInset + 4;
  const appsBottom = layout.exit ? exitBottom + exitH + 4 : bottomInset + 4;
  const appsViewportH = Math.max(0, screenH - appsTop - appsBottom);
  const gridOriginY = layout.cells.length > 0 ? Math.min(...layout.cells.map((c) => c.icon.y * scale)) : 0;
  const visibleCells = layout.cells
    .map((c) => {
      const iconTop = c.icon.y * scale - gridOriginY;
      const labelTop = c.label.y * scale - gridOriginY;
      const labelH = Math.max(c.label.h * scale, labelLH);
      return { cell: c, iconTop, labelTop, labelH };
    })
    .filter(({ labelTop, labelH }) => labelTop + labelH <= appsViewportH);
  const shapeLabel = intl.formatMessage(shape === 'phone' ? previewMessages.phone : previewMessages.tablet);
  const orientationLabel = intl.formatMessage(orientation === 'portrait' ? previewMessages.portrait : previewMessages.landscape);
  const fallbackLetter = intl.formatMessage(previewMessages.pinnedFallbackLetter);

  return (
    <div className="v2-lk" aria-label={intl.formatMessage(previewMessages.regionLabel)}>
      <div className="v2-lk__head">
        <div className="v2-lk__headtext">
          <span className="v2-eyebrow">{intl.formatMessage(previewMessages.title)}</span>
          <span className="v2-lk__sub">{intl.formatMessage(previewMessages.subtitle)}</span>
        </div>
        <div className="v2-lk__controls">
          <Segmented<DeviceShape>
            aria-label={intl.formatMessage(previewMessages.hardwareLabel)}
            size="sm"
            value={shape}
            onChange={setShape}
            options={[
              { value: 'phone', label: intl.formatMessage(previewMessages.phone) },
              { value: 'tablet', label: intl.formatMessage(previewMessages.tablet) },
            ]}
          />
          <Button
            size="sm"
            icon={<IconSync size={13} />}
            onClick={() => setOrientation((o) => (o === 'portrait' ? 'landscape' : 'portrait'))}
          >
            {intl.formatMessage(previewMessages.rotate)}
          </Button>
        </div>
      </div>

      <div className="v2-lk__grid">
        {/* Hardware device frame */}
        <div className="v2-lk__stage">
          <div className="v2-lk__hardware" style={HARDWARE_VARS}>
            <div className="v2-lk__bezel">
              {/* Side hardware buttons reacting to kioskLockVolume & kioskLockButtons */}
              <span
                className={cx('v2-lk__hwbtn v2-lk__hwbtn--vol', volumeLocked && 'is-locked')}
                aria-hidden="true"
              />
              <span
                className={cx('v2-lk__hwbtn v2-lk__hwbtn--pwr', powerLocked && 'is-locked')}
                aria-hidden="true"
              />

              <div className={cx('v2-lk__screen', !kioskOn && 'is-off')} style={screenStyle}>
                {kioskOn && image && placedImg ? (
                  <img className="v2-lk__wallpaper" src={image.src} alt="" style={px(placedImg, scale)} />
                ) : null}

                {/* Live Android status bar */}
                {kioskOn && systemInfo ? (
                  <div className="v2-lk__statusbar" style={{ height: statusH }}>
                    <span>9:41</span>
                    <span className="v2-lk__statusicons">
                      {notifications ? <span>●</span> : null}
                      <span>{intl.formatMessage(previewMessages.wifi)}</span>
                      <span>100%</span>
                    </span>
                  </div>
                ) : null}

                {/* Kiosk off OR pinned single-app mode OR launcher grid */}
                {!kioskOn ? (
                  <div className="v2-lk__off">
                    <span className="v2-lk__off-title">{intl.formatMessage(previewMessages.kioskOffTitle)}</span>
                    <span className="v2-lk__off-sub">{intl.formatMessage(previewMessages.kioskOffSub)}</span>
                  </div>
                ) : isPinned ? (
                  <div
                    className="v2-lk__pinned"
                    style={{ top: topInset + 12, bottom: bottomInset + 12 }}
                  >
                    <span className="v2-lk__pinned-tile">{iconLetter(pinned ?? fallbackLetter) ?? fallbackLetter}</span>
                    <span className="v2-lk__pinned-title">{pinned}</span>
                    <span className="v2-lk__pinned-sub">{intl.formatMessage(previewMessages.pinnedSub)}</span>
                  </div>
                ) : (
                  <div className="v2-lk__launcher">
                    {layout.header ? (
                      <span
                        className="v2-lk__header"
                        style={{
                          left: headerLeft,
                          top: headerTop,
                          maxWidth: Math.max(0, screenW - headerLeft * 2),
                          height: headerLH,
                          fontSize: headerFont,
                          lineHeight: `${headerLH}px`,
                        }}
                      >
                        {layout.header.text}
                      </span>
                    ) : null}
                    {layout.cells.length === 0 ? (
                      <span className="v2-lk__emptygrid">{intl.formatMessage(previewMessages.emptyGridHint)}</span>
                    ) : (
                      <div className="v2-lk__apps" style={{ top: appsTop, bottom: appsBottom }}>
                        {visibleCells.map(({ cell: c, iconTop, labelTop, labelH }, idx) => (
                          <span key={idx}>
                            <span
                              className="v2-lk__appicon"
                              style={{
                                ...px(c.icon, scale),
                                top: iconTop,
                                borderRadius: Math.max(6, 14 * scale),
                                fontSize: Math.max(9, c.icon.w * 0.42 * scale),
                              }}
                            >
                              {iconLetter(c.name) ?? ''}
                            </span>
                            <span
                              className="v2-lk__applabel"
                              style={{
                                ...px(c.label, scale),
                                top: labelTop,
                                height: labelH,
                                fontSize: labelFont,
                                lineHeight: `${labelLH}px`,
                              }}
                            >
                              {c.name}
                            </span>
                          </span>
                        ))}
                      </div>
                    )}
                    {layout.exit ? (
                      <span
                        className="v2-lk__exitbtn"
                        style={{
                          left: '50%',
                          bottom: exitBottom,
                          transform: 'translateX(-50%)',
                          minWidth: Math.round(layout.exit.button.w * scale),
                          maxWidth: Math.max(0, screenW - 16),
                          height: exitH,
                          paddingInline: Math.max(6, Math.round(10 * scale)),
                          fontSize: exitFont,
                          lineHeight: 1,
                          borderRadius: Math.max(5, Math.round(10 * scale)),
                        }}
                      >
                        {intl.formatMessage(previewMessages.exitKiosk)}
                      </span>
                    ) : null}
                  </div>
                )}

                {/* Live Android navigation bar */}
                {kioskOn && (homeAllowed || recentsAllowed) ? (
                  <div className="v2-lk__navbar" style={{ height: navH }}>
                    <span className="v2-lk__navglyph">◁</span>
                    {homeAllowed ? <span className="v2-lk__navglyph">○</span> : null}
                    {recentsAllowed ? <span className="v2-lk__navglyph">□</span> : null}
                  </div>
                ) : null}
              </div>
            </div>
          </div>
          <span className="v2-lk__caption">
            {shapeLabel} · {orientationLabel}
            {!kioskOn
              ? intl.formatMessage(previewMessages.captionKioskOff)
              : !exitVisible
                ? intl.formatMessage(previewMessages.captionTapExit)
                : ''}
          </span>
        </div>

        {/* Live enforced policy posture */}
        <div className="v2-lk__posture">
          <div className="v2-lk__matrix">
            {policies.map((p) => (
              <div key={p.key} className="v2-lk__cell">
                <span className="v2-lk__clabel">{p.label}</span>
                <span className={cx('v2-lk__cval', `is-${p.tone}`)}>
                  {p.tone === 'locked' ? <IconLock size={12} /> : null}
                  <span>{p.state}</span>
                </span>
              </div>
            ))}
          </div>

          {restrictions.length > 0 ? (
            <div className="v2-lk__locks">
              <span className="v2-lk__clabel">{intl.formatMessage(previewMessages.restrictionsTitle)}</span>
              <div className="v2-lk__tags">
                {restrictions.map((r) => (
                  <span key={r} className="v2-lk__tag">
                    {r}
                  </span>
                ))}
              </div>
            </div>
          ) : null}
        </div>
      </div>
    </div>
  );
}
