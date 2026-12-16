# Morrowa 議事録 — アラームの独立アプリ化(MyClock)と、今のアラームの不具合修正・モーダル作り直し (2026-12-15)

## 1. 何を決める会議だったか

アラームを morrowa から切り離し、Fossify Clock のフォーク「MyClock」(`namamiso/MyClock`)として作る計画の細部を詰めた。
あわせて「morrowa の今のアラームは通知が一度も来ない」という報告を調べ、モーダルの作り直しを行った。

## 2. 決定事項(ユーザー決定)

| 議題 | 決定 |
|---|---|
| A. 置き場所 | `namamiso/MyClock`(FossifyOrg/Clock のフォーク) |
| B. アプリ名 | 「MyClock」。`applicationId` は `app.morrowa.clock`(debug ビルドは `app.morrowa.clock.debug`) |
| C. 署名の鍵 | 専用の鍵は作っていない(同日、ユーザー回答)。morrowa も MyClock も Mac のデバッグ鍵(`~/.android/debug.keystore`)で署名する。同じ Mac でビルドすれば `signature` 保護の条件を満たす |
| D. 体制 | Claude 本体と Claude のサブエージェントで分担・並行。Codex 前提にはしない |
| E. 鳴り方 | アラームごとに「通知だけ」か「全画面表示」かを選べるようにする |
| F. Habit のくり返し | 案2。MyClock の曜日くり返しに入れる。「その日達成済みなら鳴らさない」も実装する。さらに MyClock に「くり返しアラームをオフにしたら、次の日に自動でオンへ戻す」選択項目を付ける |
| G. 控え | morrowa 側の `alarms` 表は残す |
| H. Tasker | MyClock の設定で合言葉を決め、Intent に添える。合言葉が合えば全操作(一覧・追加・変更・削除)を許す |
| I. 同期への備え | UUID と更新時刻の列を今のうちに足す |
| J. 文書 | この議事録を残し、仕様書 8 章と `AGENTS.md` に改定の注記を入れる |

もとの計画書からそのまま生きる点: 鳴らすのは必ず端末内の MyClock(`setAlarmClock`)。morrowa と Tasker はサーバーを通さず直接たのむ。
Claude(MCP)だけ同期サーバー経由。GPL-3.0 のまま。同期サーバーと MCP は Todo/Habit の同期とまとめて後で行う。

## 3. morrowa の今のアラームの診断(通知が来ない理由)

コードを読んで、次の原因を確認した。上ほど影響が大きい。

1. **通知の許可を一度も求めていない。** `POST_NOTIFICATIONS` はマニフェストに書いてあるだけで、実行時に許可を求める処理がどこにもなかった。
   Android 13 以降は許可がないと通知は出ない。受信側は `areNotificationsEnabled()` が false だと黙って何もしないため、失敗にも気づけない。
   端末の設定で手動で許可していない限り、通知は絶対に来ない状態だった。
2. **アプリを入れ直すと予約が消える。** AlarmManager の予約は、アプリの更新や強制停止で消える。予約し直すのは端末の再起動時だけで、
   ランチャー起動時に入れ直すのは 20:00 の未達習慣通知だけだった。Mac から入れ直すたびに、ToDo / Habit のアラームは再起動するまで消えたままになる。
3. **exact alarm が使えない時の代替が Doze に弱い。** `setWindow` は端末が眠っている間は後回しにされる。
4. そのほか: Habit アラームがルール(曜日・毎月◯日)も達成済みかも見ずに毎日鳴る作りだった。ToDo は予定日を見ていなかった。
   ゴミ箱へ入れた項目のアラームも鳴る作りだった。名前を変えても通知の題は古いままだった。未達習慣通知の件数は、その日が対象でない習慣も数えていた。

## 4. 今回 morrowa に入れた変更(ブランチ `claude/alarm-modal-ui`)

### 画面
- 長押しメニューから「アラーム設定」を外した。`ui/AlarmEditDialog.kt` は削除。
- Habit の編集モーダル: 頻度の下に「アラーム」欄(オン・オフのスイッチ+時・分の上下スクロール)。
- ToDo の編集モーダル: 「予定日」欄(スイッチ+年・月・日の上下スクロール)、その下に Habit と同じ「アラーム」欄。
- 新規ファイル: `ui/WheelPicker.kt`(上下スクロールの選択部品)、`ui/AlarmSection.kt`(アラーム欄と下書き `AlarmDraft`)。
- 保存ボタンを押すまで確定しない。新規追加の時も、項目を作った直後にアラームを保存する。
- スイッチをオフにしても行は残し、時刻を覚えておく(DB の形は変えていない。Room の version は 3 のまま)。

### 通知まわり
- `MorrowaNotificationPermission.kt` を追加。ランチャー起動時と、アラームをオンで保存した時に通知の許可を求める。
- ランチャー起動時に `MorrowaAlarmRescheduler.rescheduleAll` を呼ぶ。`MorrowaBootReceiver` は `MY_PACKAGE_REPLACED` も受ける。
- `AlarmScheduler` の代替を `setAndAllowWhileIdle` に変更。
- `MorrowaAlarmReceiver`: 鳴る時点で DB を読み直す。Habit は「対象日かつ未達成」の時だけ、ToDo は「予定日なし、または予定日が今日」の時だけ通知。
  ゴミ箱・アーカイブ済みは通知しない。題は最新の名前を使う。未達習慣通知の件数は対象日の習慣だけ数える。

### 検証の状態
- **ビルド未確認。** この作業環境は Android のビルド道具の配布元(dl.google.com)に届かず、コンパイルできなかった。
  コードは読み返しで確認したのみ。Mac でのビルドと実機確認が必要。
- 実機で見る点: 初回のランチャー起動で通知許可の問い合わせが出るか。1〜2分後のアラームを設定して通知が来るか。
  上下スクロールがモーダル全体のスクロールとぶつからないか。入れ直し後もアラームが鳴るか。

### 見つけたが今回は直していないもの
- Habit の編集モーダルは、既存の頻度を読み込まず常に「毎日」を表示し、保存しても頻度を更新しない(名前とメモだけ更新)。

## 5. 未決事項

1. ~~MyClock の `applicationId`~~ → `app.morrowa.clock` に決定(同日)。コードの置き場(`namespace`)は `org.fossify.clock` のまま固定する。アイコン色を切り替える機能が新しい ID で動くかは実機で要確認(色違いの別名は `org.fossify.clock...` の名前のまま)。
2. ~~署名の鍵~~ → 専用の鍵は無し、両方とも Mac のデバッグ鍵で署名する(同日、ユーザー回答)。以下は経緯。
   **署名の鍵。** ContentProvider の書き込みを `signature` 保護にするには、morrowa と MyClock が同じ鍵で署名されている必要がある。
   morrowa は、ルートの `build.gradle` がリリース鍵の設定がなければデバッグ鍵で署名する作り。Mac のデバッグ鍵(`~/.android/debug.keystore`)で両方をビルドすれば条件は満たせる。
   Mac で専用のリリース鍵を作っているかどうかを確認する。
3. ~~MyClock へ push できない~~ → GitHub アプリに両リポジトリが追加され、push できるようになった(同日)。以下は経緯。
   **MyClock へ push できない。** Claude の GitHub アプリが `namamiso/MyClock` に入っていない(2026-12-15 時点で再確認、拒否)。
   https://github.com/apps/claude/installations/select_target で対象に加える必要がある。
4. ~~F(案2)で表せないもの~~ → **MyClock に「毎月◯日」のくり返しを足す**ことに決定(同日、ユーザー決定)。
   morrowa が次の1回を入れ直す案は採らない。
   - DB v3 で足す列に `month_days`(毎月鳴らす日の一覧。複数可)を加える。曜日くり返し(`days`)とはどちらか一方。
   - 31日など、その月に無い日は、その月だけ鳴らさない(morrowa の Habit ルールと同じ扱い)。
   - 変える場所: `getTimeOfNextAlarm` の次回計算、`Alarm.isRecurring`、編集画面(曜日の並びの下に日付の選択)、一覧の表示、`firstDayOrder` の並べ替え。
   - **くり返しの期間(開始日・終了日)も MyClock に持たせる**(同日、ユーザー決定)。列 `start_date` / `end_date` を足す。どちらも空でよい。
     - 開始日より前の回は鳴らさない。終了日は morrowa の Habit ルールと同じく「その日を含まない」(`habitDay < endDate` の間だけ有効)。
     - 終了日を過ぎたくり返しアラームは、次回が無いので予約しない。一覧には残し、消すかどうかは依頼元(morrowa)が決める。
     - 曜日くり返し・毎月くり返しの両方に効く。日付つきの1回きりアラームには使わない。
     - 変える場所は `getTimeOfNextAlarm`(期間の外の回を飛ばす)と編集画面(期間の入力欄)。
5. 同期の間隔と許せる遅れ(Todo/Habit の同期計画とまとめて決める)。
6. MyClock 連携後、morrowa 自身の通知リマインドを残すか(案: MyClock があれば寄せ、なければ今の通知。未達習慣通知は morrowa に残す)。
   → **案のとおりに決定**(2026-12-16、ユーザー決定)。MyClock へ渡せた時は morrowa 自身の項目通知を止めて MyClock に任せる。20:00 の未達習慣通知は morrowa に残す。実装済み(7章)。

## 6. MyClock(Fossify Clock)の調査結果 — どこを変えるか

対象: `namamiso/MyClock` コミット ef5946c。パスは `app/src/main/kotlin/org/fossify/clock/` からの相対。

### 土台
- アラームの DB は Room ではなく素の `SQLiteOpenHelper`(`helpers/DBHelper.kt`、`DB_VERSION = 2`、表名はなぜか `contacts`)。
- 列を足す時は 4 か所をそろえる: `onCreate` の表定義、`onUpgrade` の `ALTER TABLE`、`fillAlarmContentValues`、`getAlarms` の列一覧と読み出し。`oneShot` 列が手本。
- **落とし穴:** `onUpgrade` が `oldVersion == 1` の判定。段階式(`< 2`、`< 3`)に直さないと 1→3 の更新で新しい列が入らない。
- **落とし穴:** `getAlarms` は行ごとの例外を握りつぶす。列名を間違えるとアラームが黙って全部消えて見える。
- **落とし穴:** `updateAlarmEnabledState` は別経路で書くので、更新時刻をここでも更新する。削除は物理削除なので、同期には削除の印が要る。
- テストは無い。ビルドは `./gradlew assembleFossDebug`(Gradle 9.8.2、compileSdk 36、JDK 17)。

### 足す列(DB v3 で一度にまとめて足す)
`date`、`month_days`、`start_date`、`end_date`、`source`、`external_id`、`uuid`、`updated_at`、鳴り方(`ring_mode`)、自動でオンに戻す設定(`auto_reenable`)、飛ばす期限(`skip_until`)。
`uuid` は `ALTER TABLE` の既定値で入れられないので、`onUpgrade` の中で全行に振る。

### 機能ごとの変更点
- **日付つき:** `helpers/Constants.kt` の `getTimeOfNextAlarm`(過去の日付は null)、`updateNonRecurringAlarmDay`(日付つきは対象外に)、
  `helpers/AlarmController.kt` の `rescheduleEnabledAlarms`、`dialogs/EditAlarmDialog.kt` と `dialog_edit_alarm.xml`、`adapters/AlarmsAdapter.kt`。
- **出どころの表示:** `AlarmsAdapter.setupView` と `item_alarm.xml` に小さな表示を足す。
- **鳴り方(E):** いまは `AlarmReceiver` → `AlarmController.onAlarmTriggered` → `AlarmService`(音と振動をくり返す)→ `AlarmNotificationHelper` の全画面 Intent → `AlarmActivity`。
  「通知だけ」は `onAlarmTriggered` で分け、サービスを起こさず別チャンネルの通知を 1 回出す。通知 ID はアラームごとにする。
- **飛ばす・自動で戻す(F):** 既存の `skipNextOccurrence` は DB に何も残さず、アプリを開くたび・再起動・時刻変更で予約し直されてしまう。
  `skip_until` 列を持たせ、次回時刻の計算でそれより前の回を飛ばす形に作り直す。
  「オフにしたら次の日オンへ戻す」も、morrowa からの「今日は達成済みなので飛ばす」も、標準の `DISMISS_ALARM` も、この一つの仕組みに寄せる。
- **外部窓口:** `providers/AlarmsProvider.kt` を新設(`signature` 保護の独自許可)。変更後は `scheduleNextOccurrence` と `AlarmEvent.Refresh`。
  Tasker 用は `receivers/ExternalCommandReceiver.kt`(合言葉つき。Tasker 側は Package と Class の指定が必要)。合言葉は `helpers/Config.kt` と設定画面に。
- **ID・名前・アイコン:** `gradle.properties` の `APP_ID`。**`namespace` も同じ値を使っているので、`namespace = "org.fossify.clock"` と固定して切り離す**
  (そうしないと R や BuildConfig の import が全部壊れる)。名前は `donottranslate.xml` と各言語の `app_launcher_name`。アイコン色違いの activity-alias は要確認。
- **バックアップ:** 取り込みは未知の項目があると失敗する設定。新しい列は既定値つきで足し、重複判定は `uuid` に変える。

### 進める順番
1. ID と名前を変え、`namespace` を固定してビルドが通る状態にする。
2. DB v3(全列を一度に)とモデル、バックアップ。
3. 次回時刻の計算、`skip_until` 方式の飛ばし、自動でオンに戻す。
4. 編集画面と一覧の画面。
5. 鳴り方の分岐。
6. 外部窓口(ContentProvider、許可、Tasker、合言葉)。
7. morrowa からつなぐ → Tasker → 同期サーバーと MCP。

2 が終われば、3(計算)・4(画面)・5(鳴り方)・6(窓口)は別々のサブエージェントで並行できる。`AlarmController.onAlarmTriggered` と `AndroidManifest.xml` だけは触る順番を決める。

### 見つけた既存の不具合(本家由来)
- `IntentHandlerActivity.setNewAlarm`: 既存のアラームをオンにして `finish()` したあと return が無く、新しいアラームも作ってしまう。
- 10分前通知の予約が全アラーム共通の番号で、最後の 1 件しか残らない。

## 7. 引き継ぎ後の実装結果(2026-12-15、同日)

ビルドできる環境(環境「morrowa」。`dl.google.com` に加えて `jitpack.io` / `www.jitpack.io` を許可)で進めた。

### 検証できたこと
- morrowa `claude/alarm-modal-ui`: 修正なしで `:assembleLawnWithQuickstepGithubDebug` が通った(4章の「ビルド未確認」は解消)。
- MyClock: `assembleFossDebug` が通る。次回時刻の計算は単体テスト 12 件(`NextAlarmTimeTest`)が通る。
- **実機・エミュレータでの動作は未確認。** 通ったのはコンパイル、APK の組み立て、計算の単体テストまで。

### MyClock(ブランチ `claude/myclock-alarm-core`。`claude/myclock-app-id` の上に 2 コミット)
6章の順番 2〜6 を実装した。
- **DB v3:** 列 `date` `month_days` `start_date` `end_date` `source` `external_id` `uuid` `updated_at` `ring_mode` `auto_reenable` `skip_until` を一度に追加。
  `onUpgrade` は段階式(`< 2`、`< 3`)。削除の印は別表 `deleted_alarms`(uuid と削除時刻)。読めない行はログに出す。
  `month_days` は「日 − 1」ビットの整数。日付は `yyyy-MM-dd` の文字列。
- **次回時刻:** `getTimeOfNextAlarm(alarm, now)`。日付つき > 毎月 > 曜日 の順でどれか一つ。開始日より前・終了日以降(終了日は含まない)・`skip_until` 以前の回は飛ばす。
- **飛ばし:** 「次の回を飛ばす」(10分前通知、標準の `DISMISS_ALARM`)は `skip_until` に残す。
  「オフにしても次の日にオンへ戻す」をオンにしたくり返しアラームは、スイッチを切ると無効にはならず、その日の終わりまで飛ばす。スイッチは「有効かつ飛ばし中でない」時だけオン表示。
- **鳴り方:** `ring_mode` 0 = 全画面(従来)、1 = 通知だけ(サービスを起こさず、別チャンネルの通知を 1 回。10分前通知も出さない)。
- **画面:** 編集画面に「毎月」「日付を指定」「開始日」「終了日」「次の日にオンへ戻す」「通知だけ」を追加。一覧に出どころ(「morrowa から」)と飛ばし中・終了の表示。
- **窓口(morrowa 用):** `providers/AlarmsProvider`。authority は `<applicationId>.alarms`、許可は `<applicationId>.permission.MANAGE_ALARMS`(`signature`)。
  `/alarms`(`?source=`)、`/alarms/<id>`、`/alarms/external/<source>/<external_id>`。`source` + `external_id` が同じなら追加ではなく変更になる。項目名は `helpers/ExternalAlarms.kt`。
- **窓口(Tasker 用):** `receivers/ExternalCommandReceiver`。action `app.morrowa.clock.action.ALARM_COMMAND`、extras に `secret`(合言葉)と `command`(`list` / `add` / `update` / `delete`)。
  合言葉は設定画面「ほかのアプリ」で決める。未設定の間はすべて断る。結果は action `app.morrowa.clock.action.ALARM_RESULT` で返す。
- **本家由来の不具合を 2 件修正:** `SET_ALARM` で既存アラームをオンにしたあと新しいアラームも作っていた件。10分前通知の予約が全アラーム共通で最後の 1 件しか残らなかった件。

### morrowa(ブランチ `claude/myclock-bridge`。`claude/alarm-modal-ui` の上に 1 コミット)
- `MyClockBridge.kt` を追加。MyClock が入っていて窓口に届く時は、オンになっている Habit / ToDo のアラームを MyClock へ渡す(`external_id` は `HABIT:<id>` / `TODO:<id>`)。
  - Habit: 現在のルールをそのまま渡す(毎日・曜日・毎月◯日、開始日・終了日)。今日達成済みなら今日の分を飛ばし、取り消したら戻す。ゴミ箱・アーカイブは MyClock から消す。
  - ToDo: 予定日があればその日だけ、なければ毎日。ゴミ箱と、予定日が過ぎたものは MyClock から消す。
  - 違いのある項目だけを書く。鳴り方は作成時だけ「通知だけ」で渡し、あとは MyClock 側での変更を尊重する。
  - morrowa の DB(habits / habit_rules / habit_completions / todos / alarms)が変わるたびに自動で渡し直す。ランチャー起動時と再起動時にも行う。
- MyClock へ渡せた時は、morrowa 自身の項目アラームの予約を消す(二重に鳴らさない)。20:00 の未達習慣通知は morrowa に残す。
- MyClock が無い、または鍵が違って断られた時は、今までどおり morrowa の通知で知らせる。
- マニフェストに MyClock の許可(本番用と debug 用)を追加。`alarms` 表は残したまま(G)。

### 残っていること
- 実機確認(両方を同じ Mac でビルドして入れる)。見る点は 4章の項目に加えて、MyClock の一覧に「morrowa から」のアラームが並ぶか、達成で今日の分が止まるか、Tasker から合言葉つきで追加できるか。
  morrowa を先に入れていて連携しない場合は、MyClock を入れたあとで morrowa を入れ直す(許可は入れた時に与えられるため)。
- Habit の 1 日の区切りは 4:00 だが、MyClock は 0:00 で日を数える。0:00〜4:00 に鳴らす Habit アラームは、対象日と「今日の分を飛ばす」が 1 日ずれる。未対応。
- Habit の編集モーダルが頻度を読み込まない・保存しない件(4章)は未着手。
- アプリのアイコンは Fossify Clock のまま。アイコン色の切り替えは実機で未確認。
- 同期サーバーと MCP(Todo/Habit の同期とまとめて後で)。

