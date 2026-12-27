import { useMemo, useState, type CSSProperties } from 'react';
import { browserMeasure, KIOSK_FONT, launcherLayout } from '../../data/kioskLauncherLayout';
import { DEFAULT_FOCAL, placement, toHex, type Box, type FitMode, type FocalPoint, type KioskColours } from '../../data/kioskScrim';
import { iconLetter } from '../../data/kioskLabelLines';
import type { Configuration } from '../../api/configurations';
import { Button, IconLock, IconSync, Segmented } from '../../ui';
import { cx } from '../../ui/cx';
import './LiveKioskPolicyPreview.css';

type DeviceShape = 'phone' | 'tablet';
type Orientation = 'portrait' | 'landscape';

const SHAPES: Record<DeviceShape, { short: number; long: number; label: string }> = {
  phone: { short: 360, long: 740, label: 'Phone' },
  tablet: { short: 768, long: 1024, label: 'Tablet' },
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
  const [shape, setShape] = useState<DeviceShape>('phone');
  const [orientation, setOrientation] = useState<Orientation>('portrait');

  const win = useMemo(() => {
    const d = SHAPES[shape];
    return orientation === 'portrait' ? { w: d.short, h: d.long } : { w: d.long, h: d.short };
  }, [shape, orientation]);

  const maxH = orientation === 'portrait' ? 400 : 250;
  const maxW = orientation === 'portrait' ? 230 : 380;
  const scale = Math.min(maxW / win.w, maxH / win.h);

  const exitVisible = draft.kioskExit === true;
  const systemInfo = draft.kioskSystemInfo === true;
  const notifications = draft.kioskNotifications === true && draft.kioskHome === true;
  const homeAllowed = draft.kioskHome === true;
  const recentsAllowed = draft.kioskRecents === true && homeAllowed;
  const powerLocked = draft.kioskLockButtons === true;
  const volumeLocked = draft.kioskLockVolume === true;
  const keyguardAllowed = draft.kioskKeyguard === true;
  const hasPin = typeof draft.password === 'string' && draft.password.trim().length > 0;
  const isPinned = pinned != null;

  const measureFn = useMemo(() => browserMeasure(KIOSK_FONT), []);
  const layout = useMemo(
    () =>
      launcherLayout(win, isPinned ? [] : [...appNames], {
        iconSize: draft.iconSize as string | undefined,
        exitVisible: exitVisible && !isPinned,
      }, measureFn),
    [win, isPinned, appNames, draft.iconSize, exitVisible, measureFn],
  );

  const placedImg = useMemo(() => {
    if (!image) return null;
    const p = placement(image.width, image.height, win.w, win.h, image.fit, image.focal ?? DEFAULT_FOCAL);
    return { x: p.x, y: p.y, w: p.w, h: p.h };
  }, [image, win]);

  const screenStyle = {
    width: win.w * scale,
    height: win.h * scale,
    '--kbg-bg': toHex(colours.background),
    '--kbg-text': toHex(colours.text),
  } as CSSProperties;

  const policies = useMemo<PolicyBadge[]>(() => {
    const items: PolicyBadge[] = [
      {
        key: 'mode',
        label: 'Launcher',
        state: isPinned ? `Pinned: ${pinned}` : appNames.length ? `${appNames.length} app${appNames.length === 1 ? '' : 's'} in grid` : 'Empty grid',
        tone: 'neutral',
      },
      {
        key: 'exit',
        label: 'Exit path',
        state: exitVisible ? (hasPin ? 'Button + PIN' : 'Visible button') : hasPin ? '7-tap + PIN' : 'Console only',
        tone: exitVisible ? 'open' : 'locked',
      },
      {
        key: 'status',
        label: 'Status bar',
        state: systemInfo ? (notifications ? 'Shown + shade' : 'Shown, shade off') : 'Hidden',
        tone: systemInfo ? 'open' : 'locked',
      },
      {
        key: 'nav',
        label: 'Navigation',
        state: homeAllowed ? (recentsAllowed ? 'Home + Recents' : 'Home only') : 'Locked',
        tone: homeAllowed ? 'open' : 'locked',
      },
      {
        key: 'hardware',
        label: 'Buttons',
        state:
          powerLocked && volumeLocked
            ? 'Power & Vol locked'
            : powerLocked
              ? 'Power locked'
              : volumeLocked
                ? 'Volume muted'
                : 'Unlocked',
        tone: powerLocked || volumeLocked ? 'locked' : 'open',
      },
      {
        key: 'lockscreen',
        label: 'Lock screen',
        state: keyguardAllowed ? 'Allowed' : 'Suppressed',
        tone: keyguardAllowed ? 'open' : 'locked',
      },
    ];
    return items;
  }, [isPinned, pinned, appNames.length, exitVisible, hasPin, systemInfo, notifications, homeAllowed, recentsAllowed, powerLocked, volumeLocked, keyguardAllowed]);

  const restrictions = useMemo(() => {
    const tags: string[] = [];
    if (draft.disableSafeBoot !== false) tags.push('Safe Mode blocked');
    if (draft.disableFactoryReset === true) tags.push('Factory reset blocked');
    if (draft.disableScreenshots === true) tags.push('Screenshots blocked');
    if (draft.camera === false) tags.push('Camera blocked');
    if (draft.usbStorage === false) tags.push('USB blocked');
    if (draft.wifi === false) tags.push('Wi-Fi settings locked');
    if (draft.bluetooth === false) tags.push('Bluetooth blocked');
    return tags;
  }, [draft]);

  const statusH = Math.max(16, Math.round(24 * scale));
  const navH = Math.max(18, Math.round(32 * scale));

  return (
    <div className="v2-lk" aria-label="Live kiosk and policy preview">
      <div className="v2-lk__head">
        <div className="v2-lk__headtext">
          <span className="v2-eyebrow">Live device preview</span>
          <span className="v2-lk__sub">Updates in real time as you toggle kiosk rules, colors, and restrictions.</span>
        </div>
        <div className="v2-lk__controls">
          <Segmented<DeviceShape>
            aria-label="Preview hardware"
            size="sm"
            value={shape}
            onChange={setShape}
            options={[
              { value: 'phone', label: 'Phone' },
              { value: 'tablet', label: 'Tablet' },
            ]}
          />
          <Button
            size="sm"
            icon={<IconSync size={13} />}
            onClick={() => setOrientation((o) => (o === 'portrait' ? 'landscape' : 'portrait'))}
          >
            Rotate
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
                title={volumeLocked ? 'Volume buttons locked' : 'Volume buttons unlocked'}
                aria-hidden="true"
              />
              <span
                className={cx('v2-lk__hwbtn v2-lk__hwbtn--pwr', powerLocked && 'is-locked')}
                title={powerLocked ? 'Power menu locked' : 'Power menu unlocked'}
                aria-hidden="true"
              />

              <div className="v2-lk__screen" style={screenStyle}>
                {image && placedImg ? (
                  <img className="v2-lk__wallpaper" src={image.src} alt="" style={px(placedImg, scale)} />
                ) : null}

                {/* Live Android status bar */}
                {systemInfo ? (
                  <div className="v2-lk__statusbar" style={{ height: statusH }}>
                    <span>9:41</span>
                    <span className="v2-lk__statusicons">
                      {notifications ? <span>●</span> : null}
                      <span>Wi-Fi</span>
                      <span>100%</span>
                    </span>
                  </div>
                ) : null}

                {/* Pinned single-app mode OR launcher grid */}
                {isPinned ? (
                  <div className="v2-lk__pinned">
                    <span className="v2-lk__pinned-tile">{iconLetter(pinned ?? 'A') ?? 'A'}</span>
                    <span className="v2-lk__pinned-title">{pinned}</span>
                    <span className="v2-lk__pinned-sub">Pinned full-screen</span>
                  </div>
                ) : (
                  <div className="v2-lk__launcher">
                    <span
                      className="v2-lk__header"
                      style={{
                        ...px(layout.header, scale),
                        fontSize: Math.max(9, layout.header.size * scale),
                        lineHeight: `${layout.header.h * scale}px`,
                      }}
                    >
                      {layout.header.text}
                    </span>
                    {layout.cells.length === 0 ? (
                      <span className="v2-lk__emptygrid">Assign apps to populate kiosk launcher</span>
                    ) : (
                      layout.cells.map((c, idx) => (
                        <span key={idx}>
                          <span
                            className="v2-lk__appicon"
                            style={{
                              ...px(c.icon, scale),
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
                              fontSize: Math.max(7, layout.labelSize * scale),
                              lineHeight: `${Math.max(9, layout.labelLineHeight * scale)}px`,
                            }}
                          >
                            {c.name}
                          </span>
                        </span>
                      ))
                    )}
                    {layout.exit ? (
                      <span
                        className="v2-lk__exitbtn"
                        style={{
                          ...px(layout.exit.button, scale),
                          fontSize: Math.max(8, layout.exit.size * scale),
                          borderRadius: Math.max(5, 10 * scale),
                        }}
                      >
                        Exit kiosk
                      </span>
                    ) : null}
                  </div>
                )}

                {/* Live Android navigation bar */}
                {homeAllowed || recentsAllowed ? (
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
            {SHAPES[shape].label} · {orientation}
            {!exitVisible ? ' · 7-tap top-right to exit' : ''}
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
              <span className="v2-lk__clabel">Active device restrictions</span>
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
