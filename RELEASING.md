# リリース手順（RELEASING）

このリポジトリでは、`v*` タグの push をトリガーに GitHub Actions（`.github/workflows/release.yml`）がテスト・署名付き release APK（R8 minify 有効）のビルド・署名検証・GitHub Release 作成を実行します。

**重要:** 未署名 APK（`*-unsigned.apk`）は Android 端末にインストールできないため、CI で署名用 Secrets が未設定の場合は未署名 APK を配布せず Release 作成をスキップします。

---

## 1. GitHub Secrets の設定（初回のみ）

リポジトリの **Settings > Secrets and variables > Actions** に以下を登録します。

### リリース署名用（必須）
| Secret 名 | 内容 |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | 署名用キーストア（`.jks` / `.keystore`）を Base64 エンコードした文字列 |
| `RELEASE_KEYSTORE_PASSWORD` | キーストアのパスワード |
| `RELEASE_KEY_ALIAS` | 署名鍵のエイリアス |
| `RELEASE_KEY_PASSWORD` | 署名鍵のパスワード |

Base64 エンコード例:
```bash
base64 -w 0 release.jks
```

### Antigravity OAuth クライアント注入用（任意・推奨）
| Secret 名 | 内容 |
| --- | --- |
| `ANTIGRAVITY_CLIENT_ID` | Google OAuth Client ID（未設定時はアプリ内の手動入力UIを表示） |
| `ANTIGRAVITY_CLIENT_SECRET` | Google OAuth Client Secret |

---

## 2. リリース準備・タグ push

1. `app/build.gradle.kts` の `versionCode` と `versionName` を更新し、`main` にコミットします。
2. ローカルでテストと debug / release ビルドが通ることを確認します。
3. タグを作成して push します（例: `v0.3.2`）。

```bash
git tag v0.3.2
git push origin main --tags
```

---

## 3. CI リリース作成の確認

`v*` タグを push すると `.github/workflows/release.yml` が自動実行されます。

- 実行環境: `ubuntu-latest` / JDK 17 (Temurin)
- 実行コマンド:
  1. `./gradlew test`
  2. `RELEASE_KEYSTORE_*` 環境変数を使用して `./gradlew assembleRelease`
  3. `apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk`
- 生成・添付されるファイル:
  - `OpenTokenUsage-<ver>.apk`（署名済み・minify 有効）
  - `SHA256SUMS.txt`
- 署名用 Secrets が未設定の場合、未署名 APK はアップロードされず、ワークフローのログ・Summary にスキップ理由が出力されます。

---

## 4. ローカルで署名付き Release APK をビルドする場合

リポジトリ直下に `keystore.properties`（`.gitignore` 対象）を置くか、環境変数 `RELEASE_KEYSTORE_PATH` / `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD` を設定して `./gradlew assembleRelease` を実行します。

```properties
# keystore.properties (コミット禁止)
storeFile=path/to/release.jks
storePassword=***
keyAlias=***
keyPassword=***
```

---

## 5. 旧バージョン（v0.3.0 等）からのアップデート時の注意

- `v0.3.0` の配布 APK は別の鍵（`CN=Android Debug`）で署名されていたため、新しい正規リリース鍵で署名した版を上書きインストールすると署名不一致（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）になります。
- **初回のみ既存のアプリをアンインストールしてから新規インストールしてください。**
- `AndroidManifest.xml` で `android:allowBackup="false"` が設定されているため、アンインストール時にアプリ内の設定・認証情報は消去されます。

---

## 6. アプリ内アップデート（AppUpdater）の動作

- `AppUpdater` は最新リリースの資産一覧から名前に `unsigned` を含む APK を除外し、`OpenTokenUsage-` で始まる `.apk` を優先して選択します（無ければその他の `.apk`）。
- 署名済み `OpenTokenUsage-<ver>.apk` のみがリリースに添付されるため、アプリ内アップデートからそのまま導入できます（同一署名鍵で更新される場合）。
