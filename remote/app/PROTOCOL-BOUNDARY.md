# Native client protocol boundary

The native application has a dedicated Android package identity, defined in its [Gradle configuration](build.gradle.kts). The original standalone app and DSH System/Gecko retain ownership of their private data, plugin registries, local ports, and Keystore aliases. The paired computer runs the AgentLoop, models, and tools.

## Existing source of truth

Jiuling Link v1 is specified by the plugin repository's [`protocol/README.md`](../../../dsh-jiuling-remote-lab/protocol/README.md) and implemented in its `protocol/`, `host/wire.mjs`, `desktop/protocol.mjs`, and `desktop/index.mjs`. This Android repository must not fork those JS files. The Android endpoint needs a reviewed Kotlin implementation interoperable with the same wire contract, with cross-endpoint fixtures owned by the plugin project or a versioned protocol artifact.

The current transport uses an outer verified WSS relay, then an inner TLS 1.3 channel (`ALPN dsh-link-v1`) with P-256 endpoint identities, pinned SPKI, one-use invitation proof, mutual peer authentication, explicit desktop approval, and a fresh reconnect route. A bearer-only shortcut, trust-all TLS, relay-issued identity, phone-side desktop authorization, or logging invitation/private-key material is not compatible and must not ship.

The app's `targetSdk=35` and minSdk 26 are independent from DSH System's `targetSdk=28` constraint. Do not add Termux or relax the original app's targetSdk to implement remote access.

## Narrow staged implementation

1. **Native pairing:** the app uses a Keystore P-256 identity and verified WSS with an inner TLS 1.3 channel, ALPN `dsh-link-v1`, and a pinned desktop SPKI. Frames carry a four-byte big-endian length and a strict UTF-8 JSON object up to 1 MiB. After `pair`, `approved`, nonce `ack`, and `ready`, the app saves the desktop name, route, and both identity pins with a Keystore AES-GCM key. The invitation remains transient. Forgetting a pairing in the app deletes its local record. Desktop authorization is removed on the desktop. [Device verification](README.md)
2. **Authenticated catalog reads:** the app loads the existing phone identity and checks its pin against the saved grant. `resume`, `approved`, `ack`, and `ready` authenticate the saved route and desktop. The app opens one channel per `workspace.list` or `session.list`, responds to negotiated liveness challenges during the read, and closes the channel after its matching result. If the pinned desktop sends a revocation during the read, the app removes the local grant before sending `revoke-ack`.
3. **Session detail:** `session.history` reads use the same authenticated channel lifecycle as the catalog and include both workspace and session identifiers. Older reads keep the original `throughSeq` and send the first raw record's sequence as the exclusive `beforeSeq`. The native client validates the returned cut and sequence range, then displays text from committed user and assistant messages. The foreground `session.subscribe` selects frames by workspace, session and subscription ID. It accepts an opening snapshot before the matching RPC result, then displays ordered committed text after acknowledgement. It suppresses replayed sequences and closes the channel on a gap. Recovery authenticates a fresh channel and replaces the live window with the new opening snapshot. Process-local assistant chunks and tool presentation remain pending.
4. **First write path:** implemented bounded text send and cancel on the authenticated live-session channel, one outstanding mutation at a time. Text sends carry a fresh client request ID; the desktop adapter binds it to its durable journal. The UI clears a draft only after an `{accepted:true}` receipt. Any transport loss while a write is pending surfaces an uncertain outcome, closes the composer, stops automatic reconnect/retry, and directs the user to inspect history first. Then session options/create, model selection, interactive questions/plans, attachments, and only the desktop-granted filesystem routes.

## Protocol invariants for native code

- Desktop-only approval and workspace/machine scope stay at the desktop endpoint. The phone cannot widen them.
- Each workspace/session request must carry the authorized identifiers required by the existing desktop protocol. No arbitrary local machine paths.
- Calls and responses follow existing bounded JSON validators, 1 MiB frame cap, concurrency and queue limits. Stream events use a versioned DTO/reducer, sequence checks and snapshot recovery; raw DSH service objects do not become the public mobile UI model.
- Offline cache is explicitly stale/read-only. Revocation, identity mismatch, expiry, cancellation and uncertain writes have separate UI states. Avoid displaying internal exception strings or secrets.
- Attachments are streamed with chunk bounds/checksums, not base64-packed into one request. A lost send result is inspected in the existing session before another send.

Each catalog or history read returns a snapshot. The live detail keeps at most 24 committed text messages and closes its channel when the activity leaves the foreground or the user exits the view.
