# Changelog

## Unreleased

- Keep rules with several unnamed limits working. When a rule was sent to the API with two or more limits without a `label`, the Admin API stored the name `default` for each of them. Services could not load that rule and answered every request of its rule set with 503, and the console could not list any rule. New limits without a label now get an empty name, as the console always sent it. The console names each rule that is still stored in the old form and offers to save it again, which corrects it. Every other save corrects it too: an edit, an import or the switch. The activity log says when an edit or the switch corrected it. For an import it only counts the rules.
- Refuse token buckets that services with Redis cannot count. The console offers the token bucket first, and a large limit over a long window, such as 10,000 requests in 30 days, was saved although services with Redis then refused every request of the rule set with 503. Creating, editing, importing or switching on such a rule now fails with 400 and the code `TOKEN_BUCKET_TOO_LARGE`, and the console says how large the limit may be and which algorithm fits. The bound is 104,249 requests a day or 3,474 in 30 days. For more than seven days the console names the fixed window only, because Redis forgets a token bucket or a sliding window after seven days without a request. Switching a rule off always works.
  - The check is on in every installation. An enabled rule that is already too large cannot be edited, not even its name, until its limit or algorithm changes. An export that holds such an enabled rule cannot be imported.
  - Services that count without Redis have no such bound. When no service uses Redis, set `STUDIO_CHECK_REDIS_LIMITS=false` for the Admin API.
- Tell AI apps why services refuse a rule. The rule tools of the MCP server showed a rule that stops every request of its rule set like any other. They now name the reason and what an administrator can do about it.
- Show every change before it is saved. When only the name of a limit changed, the dialog that asks for confirmation listed nothing, and the activity log said that no field had changed. The dialog now has one row for each part of a limit that changes, and the activity log and the rule table that you can download include the names of limits. A new rule without a rule set is shown with the rule set `default`, where it goes, and the rule set of a stored rule can no longer be typed over, because a rule cannot move.
- Say what is wrong when a rule is refused. The ID of a stored rule was refused with the advice to reload and edit again. The answer to the switch could stand above the visible part of a long list. The dialog could be closed while the change was being saved. When the session had ended, the permission was gone or the server did not answer, the reason came in English in the Korean console too.
- Switch only the rule that the dialog showed. When somebody else had switched a rule off meanwhile, **Turn rule off** switched it on again. The console now sends the version of the rule with the switch. The Admin API then answers 409 and changes nothing, and the list shows the stored state. `PATCH /api/rules/{id}/toggle` takes the version as an `If-Match` header. A call without it works as before.
- Write the period of a limit in days from two days on. A limit over 30 days was shown as 720 h.
- Show the key of a rule in the edit form as it is stored. The form showed the key `global`, and every other key that it did not know, as "User ID". The stored value was not affected.
- Keep the session of Studio away from AI apps on the same computer. In the stack of `docker-compose.mcp.yml` the console was at `localhost`, and browsers send the cookies of `localhost` to every program that waits there. So a sign-in from Claude Code also handed the app the encrypted session cookie of the console. In this stack the console now opens at `http://studio.localhost:3000`. The old address `http://localhost:3000` leads there and removes the old cookie. If you were signed in at the old address, open it once in the same browser before you connect an AI app. Add `studio.localhost` to the line in your hosts file and sign in again. The setup adds the new address to the client of the console in Keycloak, also in a realm that exists already. The stock stack and installations with a host name of their own do not change.
- Return to the opened page after signing in. Studio always showed the first page, also when somebody had opened the address of a filtered view or when the session had ended in the middle of the work. Only pages of the console itself count, so a link cannot use the sign-in to lead to another site. A key lookup is not repeated, because somebody else may sign in.
- Add the page **AI apps (MCP)** to the console. It shows how to connect Claude Code, Codex and other apps to the MCP server, with the address of the installation already filled in, and what the app can and cannot read. Set `STUDIO_MCP_PUBLIC_URL` for the UI service to the same value as in the MCP server. Without it, administrators see how to add the server and viewers do not see the page in their menus. The page is not one of the role menus, and the Admin API did not change.
- Offer sample data on an empty overview. While the Admin API has no decision to show, the notice has a button **Show sample data**, and **Turn sample off** ends it. The sample is made in the browser. It is never stored, it is marked on the page and in the names of exported files, and it turns off by itself once a real decision is recorded.
- Keep the account menu inside the window on phones. It opened partly past the left edge, so some of its entries could not be read. A control that gets the focus while you tab backwards no longer stays hidden under the page header.

## 0.7.0

Studio 0.7.0 is built on FluxGate core 0.7.0. From this release on, Studio and core share the first two numbers: use Studio 0.7.x with core 0.7.x. There is no core 0.6.0, because Studio had already used 0.6.0 and 0.6.1. Install the Admin API and UI as a matching pair.

- Reset only the counters of the changed rule set. Creating, editing, switching or deleting one rule used to announce a full reload, and services answered it by deleting the counters of every rule set. An import may change several rule sets and still announces a full reload. The dialogs for switching, deleting and importing now say that counts are reset, as the save dialog already did. The delete dialog also warns that services by default refuse every request for a rule set whose last rule was deleted.
- Add an optional MCP server, `fluxgate-studio-mcp`. AI apps such as Claude Code and Codex can read rules, published policies and traffic counts through it. People sign in with their Studio account in Keycloak, and the server reads with the rights of a viewer. It cannot change anything in Studio.
- Add `docker-compose.mcp.yml`, which adds the MCP server to the local stack, and `docker/keycloak-mcp-setup`, which prepares a Keycloak realm for it. Keycloak 26.2 or newer is required for the MCP server only.
- Update core from 0.5.0 to 0.7.0. The parts that Studio uses did not change, so the stored rules, the published policies and the reload messages keep their format, and services on core 0.5.x keep working with this Studio.
- Bundle Tomcat 10.1.63 instead of 10.1.61 in the Admin API. Releases 10.1.62 and 10.1.63 fix several security issues, most of them in features that Studio does not use, such as HTTP/2, AJP and clustering.
- Update `semver` in the UI to 7.8.6 and 6.3.2 (GHSA-rfgr-cjwv-66j6).
- Leave the address of the Admin API out of the prebuilt UI. The UI bundles of 0.5.0 to 0.6.1 contain the address of the project's own Admin API. When such a UI runs without `ADMIN_API_URL`, it sends every request there over plain HTTP, together with the access token of the person who is signed in. Set `ADMIN_API_URL` for the UI service, also when you stay on an older release. A UI that you built from source or started with Compose is not affected.
- Put the user id into the access tokens of the local realm (`docker/fluxgate-realm.json`). Without it, the Compose stack refused every policy publication with 400, and the activity log had no account id. Keycloak imports the file only into an empty volume. For a stack that already exists, open the client `fluxgate-studio` in the Keycloak admin console and add the client scope `basic` as a default scope.
- Show all sample decisions of `docker/demo-events.js` in the overview. The script now removes the minute counts that Studio had already prepared for the two hours of the sample.
- Check out the Maven wrappers with LF line endings on every system, so that the images also build from a checkout on Windows.

See the [Korean release notes](docs/releases/0.7.0.ko.md) for installation and verification boundaries.

## 0.6.1

Studio 0.6.1 depends on FluxGate core 0.5.0. Install the Admin API and UI as a matching pair. The core source pin and production activation gate remain unchanged.

- Let each rule band choose the rate limit algorithm that core 0.5.0 already supports: token bucket, sliding window or fixed window. The rule form, rule list, save confirmation, audit view and simulation show it, and the Admin API accepts and returns `algorithm` on create, update, import and export. Earlier releases dropped an algorithm sent to the API, and re-importing an export reset every band to the token bucket.
- An import restores each band's algorithm. The calendar quota period and the sliding window bucket count are read only, so an import keeps them only for a band that the same rule (same rule set and id) already has in the target store, with the same label, or the same window when unlabelled. Otherwise, for example in a new store, a calendar quota band becomes a plain fixed window band of the same length and a sliding window band uses the default of 10 buckets.
- A band sent without an algorithm keeps the algorithm of the stored band with the same label, or the same window when unlabelled. A band that matches no stored band starts on the token bucket, so the API rejects with 400 an edit that drops a stored sliding or fixed window band while it sends a band without an algorithm, instead of turning that band into a token bucket. That covers renaming such a band, changing the window of such a band without a label, and removing one while adding a band in the same edit. Send the algorithm in these cases.
- Switching the algorithm of an existing band restarts that band's counter once. Right after the change each key can be allowed up to one extra window of requests on that band.
- Calendar quota bands stay on the fixed window and keep their window and label. Their calendar fields stay read only: the API rejects with 400 a different algorithm or window, a rename or a removal of such a band, also when no MongoDB rule store is configured.
- Fix removing a band, renaming a band label and changing the window of an unlabelled band, which were rejected with 400 on every rule created by Studio. The 0.6.1 console always sends each band's algorithm.
- The burst simulation still calculates every band as a token bucket. Results for sliding and fixed window bands are approximate and the console says so.
- The stored rule format does not change. Install the 0.6.1 API and UI together. With an older UI the 0.6.1 API keeps stored algorithms on every edit it accepts, but the older UI cannot change an algorithm, and because it sends none, renaming a sliding or fixed window band or changing the window of such a band without a label is rejected with 400. This UI cannot save an algorithm through an older API.

See the [Korean release notes](docs/releases/0.6.1.ko.md) for installation and verification boundaries.

## 0.6.0

Studio 0.6.0 depends on FluxGate core 0.5.0. Install the Admin API and UI as a matching pair. The core source pin and production activation gate remain unchanged.

- Add the Option E live traffic dashboard, minute history, previous-period comparison, masked private ranking and CSV export.
- Read each overview from its selected range and use exact raw events for a missing just-closed minute during the first 15 seconds after a boundary. Preserve warming responses for first starts and long coverage gaps.
- Derive live labels from client kind and mask private ranking keys.
- Mask legacy ranking, key lookup and audit response client identifiers, including nested header values. Preserve existing fingerprints, operator attribution, actor search and stored audit evidence.
- Link to the HTTPS demo.
- Update development cross-spawn to 7.1.2 and scoped minimatch to 11.0.10 with consumer-resolution tests. The lockfile audit reports zero advisories; runtime dependencies and Next.js bundled copies are unchanged.
- Stop tracking local tool and editor files while preserving local copies. Preserve the relevant framework guidance in the UI README and exclude local state from source archives.

See the [Korean release notes](docs/releases/0.6.0.ko.md) for installation and verification boundaries.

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
