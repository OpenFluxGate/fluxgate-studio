# Changelog

## 0.5.1

Studio 0.5.1 is a backport for existing Studio 0.5.0 installations; new installations and the demo use Studio 0.6.1. Studio 0.5.1 depends on FluxGate core 0.5.0. Install the Admin API and UI as a matching pair. The core source pin and production activation gate remain unchanged.

- Let each rule band choose the rate limit algorithm that core 0.5.0 already supports: token bucket, sliding window or fixed window. The rule form, rule list, save confirmation, audit view and simulation show it, and the Admin API accepts and returns `algorithm` on create, update, import and export. Earlier releases dropped an algorithm sent to the API, and re-importing an export reset every band to the token bucket.
- An import restores each band's algorithm. The calendar quota period and the sliding window bucket count are read only, so an import keeps them only for a band that the same rule (same rule set and id) already has in the target store, with the same label, or the same window when unlabelled. Otherwise, for example in a new store, a calendar quota band becomes a plain fixed window band of the same length and a sliding window band uses the default of 10 buckets.
- A band sent without an algorithm keeps the algorithm of the stored band with the same label, or the same window when unlabelled. A band that matches no stored band starts on the token bucket, so the API rejects with 400 an edit that drops a stored sliding or fixed window band while it sends a band without an algorithm, instead of turning that band into a token bucket. That covers renaming such a band, changing the window of such a band without a label, and removing one while adding a band in the same edit. Send the algorithm in these cases.
- Switching the algorithm of an existing band restarts that band's counter once. Right after the change each key can be allowed up to one extra window of requests on that band.
- Calendar quota bands stay on the fixed window and keep their window and label. Their calendar fields stay read only: the API rejects with 400 a different algorithm or window, a rename or a removal of such a band, also when no MongoDB rule store is configured.
- Fix removing a band, renaming a band label and changing the window of an unlabelled band, which were rejected with 400 on every rule created by Studio. The 0.5.1 console always sends each band's algorithm.
- The burst simulation still calculates every band as a token bucket. Results for sliding and fixed window bands are approximate and the console says so.
- The stored rule format does not change. Install the 0.5.1 API and UI together. With the 0.5.0 UI the 0.5.1 API keeps stored algorithms on every edit it accepts, but the 0.5.0 UI cannot change an algorithm, and because it sends none, renaming a sliding or fixed window band or changing the window of such a band without a label is rejected with 400. This UI cannot save an algorithm through the 0.5.0 API.
- Update development cross-spawn to 7.1.2 and scoped minimatch to 11.0.10 (#22). The lockfile audit reports zero advisories; runtime dependencies are unchanged.
- Stop tracking local tool and editor files, keep the framework documentation note in the UI README, and exclude local state from source archives. A working tree that updates from 0.5.0 drops its unmodified copies of these files.
- Build the API and UI release candidates on pushes to `release/0.5.x` as on `main`. Production activation still runs only from `main`.

Studio 0.5.1 does not include the 0.6.0 live traffic dashboard or the 0.6.0 identifier masking. The same band algorithm fix ships in Studio 0.6.1.

See the [Korean release notes](docs/releases/0.5.1.ko.md) for installation and verification boundaries.

## 0.5.0

Published the paired self-hosting Admin API and UI with the decision event explorer, source archive and checksum manifests. The release depends on FluxGate core 0.5.0.
