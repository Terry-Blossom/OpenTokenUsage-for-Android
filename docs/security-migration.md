# セキュリティ移行計画メモ: `security-crypto` → DataStore + Tink / Android Keystore

対象リリース: v0.3.13（Issue #22）では **計画メモのみ**。依存関係・ストレージ形式・ファイル名・キーは一切変更しない。

## 1. 現状（v0.3.12 / v0.3.13 共通・変更禁止）

- 依存: `androidx.security:security-crypto:1.1.0-alpha06`（`gradle/libs.versions.toml`）
- 実装: `app/src/main/java/com/opentokenusage/android/data/storage/AccountSecretsStore.kt`
- `EncryptedSharedPreferences` のファイル名: `open_token_usage_secrets_enc`
  （実体は `shared_prefs/open_token_usage_secrets_enc.xml`）
- マスターキー: `MasterKey.Builder(context).setKeyScheme(AES256_GCM)`（Android Keystore 内、エイリアスは security-crypto が生成）
- 暗号化方式: キー `AES256_SIV` / 値 `AES256_GCM`
- 保存キー: `secret_<accountId>`。値は `AccountSecret` の JSON 文字列
  （`apiKey`, `accessToken`, `refreshToken`, `expiresAtMs`, `accountId`, `sessionCookie`, `profileArn`, `awsRegion`, `@SerialName("syncBearerToken") apiServerUrl`）
- Antigravity OAuth クライアント設定も同じストアに保存:
  - accountId: `__antigravity_oauth_client__`
  - `apiKey` = OAuth Client ID、`refreshToken` = OAuth Client Secret
  - `AntigravityOAuthSettingsStore` は読み込み時に空なら `BuildConfig.ANTIGRAVITY_OAUTH_CLIENT_ID` /
    `ANTIGRAVITY_OAUTH_CLIENT_SECRET` にフォールバックする（Google Desktop OAuth 互換のため維持）。
- バックアップ除外: `AndroidManifest.xml` の `allowBackup="false"` に加え、Android 12+ では
  `res/xml/data_extraction_rules.xml` で `open_token_usage_secrets_enc.xml` と `files/otu_store/` を
  `<cloud-backup>` / `<device-transfer>` から明示除外している。

### 不変条件（移行時も必ず守る）

1. **v0.3.12 → v0.3.13 の上書きインストールで保存済み API キー・OAuth トークンが消えないこと。**
   今回の変更では `AccountSecretsStore` のファイル名・キー名・値の形式・暗号化スキームを一切変更しない。
2. `local.properties` / `keystore.properties` / GitHub Secrets 等の秘密値をログ・エラーメッセージ・例外に含めない。
3. 移行中も旧 `EncryptedSharedPreferences` は読み取り専用として保持し、新ストアへの書き込み・検証が
   完了するまで削除しない。

## 2. 目標構成（将来リリース）

- **保存先**: Jetpack DataStore（`androidx.datastore:datastore-preferences` は既に依存済み。値単位の暗号化を
  行うため Preferences DataStore または Proto DataStore を利用）。
  例: `files/datastore/otu_secrets.preferences_pb`（アプリ専用領域）。
- **暗号化**: Google Tink（`com.google.crypto.tink:tink-android`）の AEAD（AES-256-GCM）で
  `AccountSecret` の JSON を値単位で暗号化し、Base64 文字列として DataStore に保存。
  - データキー（KEK/DEK 分離）: Tink `AndroidKeysetManager` + `AndroidKeystore` のマスターキー
    （AES256_GCM、StrongBox 対応端末では `setIsStrongBoxBacked(true)` を選択可能）でラップした
    キーセットを `SharedPreferences` ではなくアプリ専用ファイル（`files/keysets/otu_secrets_keyset`）に保存。
    キーセット自体は Keystore のマスターキーで暗号化されるため、端末外へ持ち出しても復号不能。
  - 追加の関連データ（AAD）に `accountId` をバインドし、別アカウントへの値の付け替えを防止。
  - エンベロープ暗号化により将来のキーローテーション（`keysetManager.rotate()`）を可能にする。
- **代替案**: `EncryptedFile` / Tink Streaming AEAD でファイル全体を暗号化する案もあるが、
  DataStore の部分更新・原子的書き込みと相性が良い値単位 AEAD を第一候補とする。

## 3. 移行手順（段階的・ロールバック可能）

### Phase 0: 準備（本リリースでは未実施）
- 依存追加: `tink-android`（および必要なら `datastore` 本体）。
- `data_extraction_rules.xml` と `res/xml/backup_rules.xml`（API 26–30 向け `fullBackupContent`）に
  新 DataStore ファイルとキーセットファイルの除外を追加。
- 既存の `AccountSecretsStore` をインターフェース化し、テスト用のインメモリ実装・移行テストを追加。

### Phase 1: 新ストアの追加（旧ストアと併存）
- `TinkEncryptedSecretsStore` を新設し、`saveSecret` / `getSecret` / `deleteSecret` /
  `updateTokens` の 4 操作を実装。
- 書き込みは当面「旧ストア + 新ストア」の二重書き込み（または新ストアのみ書き込み）とし、
  読み込みは新ストア優先・旧ストアフォールバックとする。
- DataStore の `updateData` で原子的に更新し、`IOException` 時は `replaceData` で再試行。

### Phase 2: 初回起動時マイグレーション（冪等・クラッシュセーフ）
1. 旧 `EncryptedSharedPreferences` を **読み取り専用** で開き、`secret_*` キーを列挙。
2. 各キーの値を復号 → `AccountSecret` として検証 → Tink AEAD で暗号化 → DataStore に書き込み。
3. 書き込んだ値を読み戻して復号・一致を検証（verify-after-write）。
4. 全件成功後にのみ `migration_completed_v1` フラグを DataStore に記録。
5. 途中失敗・プロセス kill 時はフラグ未設定のまま再実行（冪等なので再マイグレーション可能）。
6. **旧 `EncryptedSharedPreferences` は少なくとも 1〜2 リリースは削除しない**（ロールバック余地確保）。
   削除は移行完了確認後のクリーンアップリリースで、旧ファイルを削除する前に
   バックアップ/復元・機種変更・アプリ更新の各経路をテストする。

### Phase 3: クリーンアップ
- 読み込み経路から旧ストアを除去し、`security-crypto` 依存と `MasterKey` エイリアスを削除。
- 旧 `open_token_usage_secrets_enc.xml` を削除（移行済みフラグがある端末のみ）。
- `docs/security-migration.md` を完了内容に更新。

## 4. エラー・鍵ローテーション方針

- Keystore キーが無効化された場合（端末ロック変更、生体認証リセット、バックアップ復元など）:
  - Tink の復号失敗を「認証情報なし」として扱い、クラッシュさせずに再入力導線へ誘導する。
  - 旧 EncryptedSharedPreferences も復号不能な場合は `getSecret` で `null` を返し、
    破損キーを削除して再保存できるようにする。
- 定期的なデータキーローテーションは `AndroidKeysetManager.rotate()` で行い、
  旧キーは復号用にキーセット内に保持（Tink が自動選択）。
- 秘密値（API キー、トークン、Client Secret、暗号化キー）はログ・例外メッセージ・クラッシュレポートに含めない。

## 5. テスト観点（Phase 1 以降で必須）

- v0.3.12 相当の旧 `EncryptedSharedPreferences` を用意した状態からの上書きインストール相当テストで、
  全 `secret_*` キー（API キー、OAuth トークン、Antigravity OAuth クライアント設定）が保持されること。
- 新規インストールでストアが空であること。
- 途中失敗・再実行の冪等性、新旧ストアの二重書き込み整合性。
- バックアップ除外（`data_extraction_rules.xml` / `backup_rules.xml`）に新ファイルが含まれること。
- Keystore キー無効化時のフォールバック動作。
