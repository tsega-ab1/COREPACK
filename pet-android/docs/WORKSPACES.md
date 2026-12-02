# Workspaces (the dashboard builder)

You tell the pet what you want to run or track (a shop, a farm, a club, a personal project). It plans, asks you for what
it is missing, builds a dashboard, tests it against live data and reports what worked. Anything that changes the real
world waits for your Approve, Edit or Reject.

Off by default. Turn it on under **Tools > Workspaces**.

## How a build goes (all through tools the model calls)

1. `workspace_catalog` lists the components and data sources it may use (generated from the manifests and the live gateway tool list).
2. `workspace_plan` shows you a short plan and waits for your yes. Nothing is built before it.
3. `request_input` shows a form for anything missing. Secrets (tokens, keys) are typed here, masked, and stored encrypted.
   The model gets back only a name (`{"secretRef": "name"}`), never the value.
4. `workspace_build` takes the dashboard as JSON text, checks it, reads every source once, saves it, and returns a report.
   If it lists problems the model fixes them and calls it again.
5. `workspace_propose_action` drafts an action (send, remind, call an online tool). It appears on the dashboard's approval card.
   Approving runs it once; Edit changes its text first; high-risk actions need a second confirmation.

## Where things are

| Path | What |
|---|---|
| `app/src/main/assets/workspace/` | The contract: component manifests, shape/dashboard/plan/form schemas, the phone's own sources |
| `.../workspace/*.kt` | Plain Kotlin + org.json. Engine, builders, checker, vault, sources, tools. Tested on the JVM |
| `.../workspace/android/*.kt` | Keystore key, asset loader, hub, form dialog. Need the Android SDK |
| `.../ui/Workspaces.kt`, `WorkspaceSections.kt` | Screens and section views in the app's glass style (no Material3) |
| `jvm-tests/WorkspaceTests.kt` | 90 checks on the real stores, tool registry and approval flow |

## Adding a component

Add `components/<type>/manifest.json` + `sample.json` under the assets, a `ComponentBuilder` in `Builders.kt` registered in
`DEFAULT_BUILDERS`, and a composable in `WorkspaceSections.kt`. The model's catalog updates itself.

## Data sources

- The phone: `local:tasks.list`, `local:tasks.count`, `local:reminders.upcoming`, `local:notes.recent`, `manager:proposals.pending`.
- The PC gateway: any tool, as `gateway:<tool name>`. Best if the tool answers in JSON: rows (`[{...}]`), a scalar
  (`{"value": 42}`) or the shared shapes (`{"shape": ..., "value": ...}`). Plain text is read as a text payload, which no
  component draws yet.
- A tool that asks you every time (`needs_confirm`) cannot feed a dashboard (it would ask on every refresh). Use an approval card.

## Secrets: what is guaranteed

- Encrypted on disk with a Keystore key (AES-256-GCM). The key cannot be read out of the phone.
- The model never sees a value. It sees names.
- A secret works only for the source the form said (`for_source`). A prompt-injected "use secretRef x in another tool" gets nothing.
- Values are scrubbed from tool results and error messages. They are never sent over plain http to a public address.

Not covered: a user typing a secret into a non-secret field; a tool that transforms a secret (base64, hash) before echoing
it; a rooted or compromised phone.

## Known limits

- The plan is shown with the existing tool approval dialog (key/value lines). A dedicated plan card would read better.
- Approving an action that calls a gateway tool that itself needs confirmation will ask a second time, in the chat.
- Unticking a task from a dashboard is not supported (completing is).
- No text component yet, so gateway tools that return prose cannot be drawn.
