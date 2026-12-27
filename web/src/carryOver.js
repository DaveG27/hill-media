// Favourites, progress and so on are saved under "server|username". If a new build uses a different
// provider address, bring what this login saved under the old one across, so nothing looks wiped.
const KINDS = ['favs', 'progress', 'watched', 'recent', 'parental'];

const split = (key) => {
  const m = /^hillmedia_(favs|progress|watched|recent|parental)_([^|]+)\|(.*)$/.exec(key || '');
  return m && { kind: m[1], server: m[2], user: m[3] };
};

/** Copies (never deletes) old entries; anything already saved under the new address wins. Returns the old addresses. */
export function carryOver(store, server, user) {
  const old = new Set();
  try {
    for (let i = 0; i < store.length; i++) {
      const k = split(store.key(i));
      if (k && k.user === user && k.server !== server) old.add(k.server);
    }
    if (!old.size) return [];
    // The address last signed in with goes first
    let last = '';
    try { last = (JSON.parse(store.getItem('hillmedia_xtream')) || {}).server || ''; } catch (e) {}
    const order = [...old].sort((a, b) => (b === last) - (a === last));
    for (const kind of KINDS) {
      const to = `hillmedia_${kind}_${server}|${user}`;
      if (store.getItem(to) !== null) continue;
      for (const from of order) {
        const v = store.getItem(`hillmedia_${kind}_${from}|${user}`);
        if (v === null) continue;
        try { store.setItem(to, v); } catch (e) {}
        break;
      }
    }
  } catch (e) {}
  return [...old];
}
