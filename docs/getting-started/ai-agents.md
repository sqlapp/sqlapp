# Use sqlapp with an AI coding agent

[Documentation index](../README.md) · [Section index](README.md)

The sqlapp skill teaches coding agents such as Claude Code and Codex which sqlapp
task fits a request, how to configure it and when to ask you first. You describe the
goal; the agent edits the build, runs the tasks and shows you the result.

## Install the skill

Run this in the project that uses sqlapp. It needs Node.js 22.20 or later:

```shell
npx skills add sqlapp/sqlapp
```

The installer is the open-source [skills CLI](https://github.com/vercel-labs/skills),
which sends anonymous usage data; set `DISABLE_TELEMETRY=1` to turn that off.

Without Node.js, copy the folder [`skills/sqlapp`](../../skills/sqlapp/SKILL.md) of the
sqlapp repository, including `references`, to the skill folder of your agent:

| Agent | Folder in your project |
|---|---|
| Claude Code | `.claude/skills/sqlapp` |
| Codex | `.agents/skills/sqlapp` |

The build needs Java 25 and the `dev.sqlapp.db` plugin. If the plugin is missing, the
agent follows [Gradle plugin getting started](../gradle-plugin/getting-started.md) and
asks before adding it.

## Ask for what you need

| Request | What the agent does |
|---|---|
| "Rename `FAX_NUMBER` to `FAX` in `CUSTOMERS` and add an `EMAIL` column" | Generates the change SQL, checks its risks, shows the migration plan and waits |
| "Move the tables and rows of this database to the new one" | Reviews the transfer, shows the tables and the DDL and waits |
| "Create HTML documentation with ER diagrams for this database" | Exports the metadata and generates the site |
| "Does the production database still match our Schema XML?" | Runs the drift check and reports the differences |
| "Find out why this database is slow" | Reports the slow statements and what the numbers do not show |
| "Fill the test database with 100 customers and 1,000 orders" | Writes the generation rules, previews the rows and waits before the insert |
| "Delete the job history older than 90 days" | Writes the policy, shows the cutoff and the number of rows and waits |

## What the agent asks you first

The skill tells the agent to:

- show the target, the task and the change, and wait for your approval before it
  changes a database;
- pass connections through environment variables and never write or print their values;
- leave table rows out of the exported Schema XML unless you ask for them;
- name the checks that it did not run.

These are instructions to the agent, not a technical barrier. For databases that
matter, give the agent a read-only account, and run the approved change yourself or in
CI.

## Update the skill

The skill describes the current version of sqlapp. When you update the plugin, run the
install command again, or copy the folder again.
