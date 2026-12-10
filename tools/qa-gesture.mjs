#!/usr/bin/env node
// Drive the two touch gestures Today's pull-to-refresh shares a surface with
// and assert each one lands where it belongs:
//
//   - a sideways drag on the Feed rings row must be left to the scroller, with
//     no pull and no Sync;
//   - a downward drag must still arm the pull and fire a Sync.
//
// The rings row is a horizontal scroller inside the same surface as the pull,
// and a thumb dragging it sideways always drifts downward. Reading only the
// vertical travel made the pull claim the gesture, block the scroll and, once
// the drift passed the arm threshold, refresh. That is a browser-only bug —
// `node --test` sees none of it (CLAUDE.md gotcha 3) — so this is the seam.
//
//   npm start
//   node tools/qa-gesture.mjs
//
// Exits 1 when the sideways drag refreshes, or the downward drag stops doing so.

import { evaluate, goto, launch, reload, sleep } from "./testing/cdp.js";

const BASE_URL = "http://localhost:8000/";
const DAY = 24 * 60 * 60 * 1000;

/** Twelve Publications overflow the 390px rings row, so it really scrolls. */
const SEED = `
const { getDatabase } = await import('/src/db.js');
const db = getDatabase();
const now = Date.now();
await Promise.all([
  db.items.clear(), db.articles.clear(), db.images.clear(), db.publications.clear(),
]);
// A fresh global Sync, so boot's syncIfStale does nothing and any Feed request
// this run records came from the gesture.
await db.meta.put({ key: 'lastSyncAt', value: now });
for (let i = 0; i < 12; i++) {
  await db.publications.put({
    id: 'p' + i, name: 'Publication ' + i, country: 'IT', language: 'it',
    category: 'news', feedUrl: 'https://test.invalid/feed' + i, siteUrl: null,
    truncated: true, custom: false, enabled: true, lastSyncedAt: now, lastError: null,
  });
  for (let j = 0; j < 2; j++) {
    await db.items.put({
      id: 'p' + i + ':' + j, publicationId: 'p' + i, feedItemId: String(j),
      title: 'Headline ' + i + '-' + j, link: 'https://test.invalid/' + i + '/' + j,
      publishedAt: now - ${DAY / 2}, summaryHtml: '<p>Summary.</p>',
      summaryText: 'Summary.', thumbnailUrl: null, read: false, saved: 0,
      readingPosition: 0, summaryOnly: false, summaryOnlyReason: null,
      hasArticle: false, fetchedAt: now, seen: false,
    });
  }
}
return null;
`;

/**
 * Dispatch one touch gesture and report what the app did with it. The probe is
 * installed after the app's window listener, so it reads the `defaultPrevented`
 * the app's own handler left behind on the same bubble phase.
 */
async function swipe(cdp, { x0, y0, dx, dy, steps = 6 }) {
  await evaluate(
    cdp,
    `window.__probe = { prevented: false, maxPull: 0 };
     window.addEventListener('touchmove', (e) => {
       window.__probe.prevented = window.__probe.prevented || e.defaultPrevented;
       const s = document.querySelector('.today__surface');
       const m = /translateY\\(([-\\d.]+)px\\)/.exec(s ? s.getAttribute('style') || '' : '');
       if (m) window.__probe.maxPull = Math.max(window.__probe.maxPull, Number(m[1]));
     }, { passive: true });
     return null;`,
  );

  await cdp.send("Input.dispatchTouchEvent", {
    type: "touchStart",
    touchPoints: [{ x: x0, y: y0, id: 1 }],
  });
  for (let i = 1; i <= steps; i++) {
    await cdp.send("Input.dispatchTouchEvent", {
      type: "touchMove",
      touchPoints: [
        { x: x0 + (dx * i) / steps, y: y0 + (dy * i) / steps, id: 1 },
      ],
    });
    await sleep(16);
  }
  await cdp.send("Input.dispatchTouchEvent", {
    type: "touchEnd",
    touchPoints: [],
  });
  await sleep(50);
  return evaluate(cdp, "return window.__probe;");
}

async function main() {
  const browser = await launch({ width: 390, height: 844 });
  let failed = false;
  try {
    const { cdp } = browser;
    // A refresh is a Sync, and a Sync is network requests. Recording them is
    // the direct read of the user's symptom.
    await cdp.send("Network.enable");
    const requests = [];
    cdp.on("Network.requestWillBeSent", (p) => requests.push(p.request.url));
    await cdp.send("Emulation.setTouchEmulationEnabled", {
      enabled: true,
      maxTouchPoints: 1,
    });
    await cdp.send("Page.addScriptToEvaluateOnNewDocument", {
      source: `try {
        localStorage.setItem('edicola.viewmode', 'feed');
      } catch (e) {}`,
    });

    await goto(cdp, BASE_URL, 2500);
    if (!(await evaluate(cdp, "return !!window.__edicolaBooted;"))) {
      throw new Error("app did not boot; is `npm start` running?");
    }
    await evaluate(cdp, SEED);
    await reload(cdp, 1800);
    await sleep(300);

    const row = await evaluate(
      cdp,
      `const r = document.querySelector('.feed__rings').getBoundingClientRect();
       return { x: r.x, y: r.y, w: r.width, h: r.height,
                rings: document.querySelectorAll('.feed__ring').length,
                scrollW: document.querySelector('.feed__rings').scrollWidth };`,
    );
    console.error(
      `rings row: ${row.rings} rings, ${Math.round(row.scrollW)}px wide in a ${Math.round(row.w)}px box`,
    );

    const x0 = row.x + row.w / 2;
    const y0 = row.y + row.h / 2;

    const sideways = await swipe(cdp, { x0, y0, dx: 220, dy: 90 });
    await sleep(600);
    const sidewaysRefreshed = requests.some((u) => u.includes("test.invalid"));
    console.error(
      `sideways dx=220 dy=90 -> claimed: ${sideways.prevented}, pulled: ${sideways.maxPull}px, refresh: ${sidewaysRefreshed}`,
    );

    requests.length = 0;
    const down = await swipe(cdp, { x0, y0, dx: 6, dy: 140 });
    await sleep(600);
    const downRefreshed = requests.some((u) => u.includes("test.invalid"));
    console.error(
      `downward dx=6 dy=140 -> claimed: ${down.prevented}, pulled: ${down.maxPull}px, refresh: ${downRefreshed}`,
    );

    failed = sidewaysRefreshed || !downRefreshed;
    for (const e of [...new Set(browser.errors)].slice(0, 5)) {
      console.error(`  ! ${e}`);
    }
  } finally {
    await browser.close();
  }
  console.error(
    failed
      ? "RED: sideways swipe refreshes, or a real pull no longer does"
      : "GREEN: sideways left alone, downward still refreshes",
  );
  process.exit(failed ? 1 : 0);
}

main().catch((error) => {
  console.error(`qa-gesture failed: ${error.message}`);
  process.exit(2);
});
