# AI コーディングエージェントで sqlapp を使う {#use-sqlapp-with-an-ai-coding-agent}

[ドキュメント一覧](../README.md) · [セクション一覧](README.md)

sqlapp のスキルは、Claude Code や Codex などのコーディングエージェントに、依頼に合う sqlapp の
タスク、その設定方法、先に確認すべき場面を教えます。目的を伝えると、エージェントがビルドを編集し、
タスクを実行して結果を示します。

## スキルをインストールする {#install-the-skill}

sqlapp を使うプロジェクトで次を実行します。Node.js 22.20 以降が必要です。

```shell
npx skills add sqlapp/sqlapp
```

インストーラーはオープンソースの [skills CLI](https://github.com/vercel-labs/skills) です。
匿名の利用状況を送信するため、止める場合は `DISABLE_TELEMETRY=1` を設定してください。

Node.js がない場合は、sqlapp リポジトリの [`skills/sqlapp`](../../skills/sqlapp/SKILL.md) フォルダーを
`references` も含めて、エージェントのスキル用フォルダーにコピーします。

| エージェント | プロジェクト内のフォルダー |
|---|---|
| Claude Code | `.claude/skills/sqlapp` |
| Codex | `.agents/skills/sqlapp` |

ビルドには Java 25 と `dev.sqlapp.db` プラグインが必要です。プラグインがない場合、エージェントは
[Gradle Plugin入門](../gradle-plugin/getting-started.md)に従い、追加する前に確認します。

## やりたいことを伝える {#ask-for-what-you-need}

| 依頼 | エージェントの動作 |
|---|---|
| 「`CUSTOMERS` の `FAX_NUMBER` を `FAX` に変えて、`EMAIL` 列を追加して」 | 変更 SQL を生成し、リスクを確認し、移行計画を示して待つ |
| 「この DB のテーブルと行を新しい DB に移して」 | 転送をレビューし、対象テーブルと DDL を示して待つ |
| 「この DB の ER 図つき HTML ドキュメントを作って」 | メタデータをエクスポートし、サイトを生成する |
| 「本番 DB は Schema XML とまだ一致している？」 | ドリフト検査を実行し、違いを報告する |

## エージェントが先に確認すること {#what-the-agent-asks-you-first}

スキルはエージェントに次のことを指示します。

- データベースを変更する前に、対象、タスク、変更内容を示して承認を待つ。
- 接続情報は環境変数で渡し、値を書き込んだり表示したりしない。
- 依頼がない限り、エクスポートする Schema XML にテーブルの行を含めない。
- 実行しなかった検査を明示する。

これはエージェントへの指示であり、技術的に防ぐ仕組みではありません。重要なデータベースでは、
エージェントに読み取り専用のアカウントを渡し、承認した変更は自分で、または CI で実行してください。

## スキルを更新する {#update-the-skill}

スキルは sqlapp の現在のバージョンを説明しています。プラグインを更新したら、インストールコマンドを
もう一度実行するか、フォルダーをもう一度コピーしてください。
