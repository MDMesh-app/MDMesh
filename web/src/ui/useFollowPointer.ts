import { useLayoutEffect, useState, type RefObject } from 'react';

/** Where the pointer was last seen, in window coordinates. */
export interface PointerAt {
  x: number;
  y: number;
}

const PAD = 8; // kept this far inside the window
const RIGHT = 12; // below-right of the pointer...
const BELOW = 20;
const ABOVE = 10; // ...or above it, when there is no room below
const STIFFNESS = 380;
const DAMPING = 2 * 0.8 * Math.sqrt(STIFFNESS); // damping ratio 0.8: settles with no overshoot to speak of
const REST = 0.2; // px and px/s: close enough to stop

const clamp = (v: number, min: number, max: number) => Math.min(Math.max(v, min), Math.max(min, max));

/**
 * Makes a fixed element trail the pointer on a spring while `active`, writing only its `transform`. The window and the
 * element's size are read when it starts and again only when they change (a window resize, a ResizeObserver on the
 * element), never per frame; a pointer move only stores the target and wakes the frame loop, which stops once the
 * element comes to rest. Returns the ref for the element.
 */
export function useFollowPointer(active: boolean, pointer: RefObject<PointerAt>) {
  const [el, setEl] = useState<HTMLElement | null>(null);
  useLayoutEffect(() => {
    if (!active || !el) return;
    let vw = 0;
    let vh = 0;
    let w = 0;
    let h = 0;
    const measure = () => {
      vw = window.innerWidth;
      vh = window.innerHeight;
      w = el.offsetWidth;
      h = el.offsetHeight;
    };
    measure();
    let { x: px, y: py } = pointer.current;
    const target = (): [number, number] => [
      clamp(px + RIGHT, PAD, vw - w - PAD),
      py + BELOW + h + PAD > vh ? clamp(py - h - ABOVE, PAD, vh - h - PAD) : clamp(py + BELOW, PAD, vh - h - PAD),
    ];
    let [x, y] = target();
    let vx = 0;
    let vy = 0;
    let frame = 0;
    let last = 0;
    const put = () => {
      el.style.transform = `translate3d(${x.toFixed(2)}px, ${y.toFixed(2)}px, 0)`;
    };
    const step = (now: number) => {
      const dt = Math.min((now - last) / 1000, 1 / 30);
      last = now;
      const [tx, ty] = target();
      vx += (STIFFNESS * (tx - x) - DAMPING * vx) * dt;
      vy += (STIFFNESS * (ty - y) - DAMPING * vy) * dt;
      x += vx * dt;
      y += vy * dt;
      if (Math.abs(tx - x) + Math.abs(ty - y) < REST && Math.abs(vx) + Math.abs(vy) < REST) {
        x = tx;
        y = ty;
        frame = 0;
      } else {
        frame = requestAnimationFrame(step);
      }
      put();
    };
    const wake = () => {
      if (frame) return;
      last = performance.now();
      frame = requestAnimationFrame(step);
    };
    const onMove = (e: PointerEvent) => {
      px = e.clientX;
      py = e.clientY;
      wake();
    };
    const onResize = () => {
      measure();
      wake();
    };
    put();
    document.addEventListener('pointermove', onMove, { passive: true });
    window.addEventListener('resize', onResize);
    const ro = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(onResize);
    ro?.observe(el);
    return () => {
      document.removeEventListener('pointermove', onMove);
      window.removeEventListener('resize', onResize);
      ro?.disconnect();
      cancelAnimationFrame(frame);
    };
  }, [active, el, pointer]);
  return setEl;
}
