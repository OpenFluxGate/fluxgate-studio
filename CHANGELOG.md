# Changelog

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

## 0.5.0

Published the paired self-hosting Admin API and UI with the decision event explorer, source archive and checksum manifests. The release depends on FluxGate core 0.5.0.
