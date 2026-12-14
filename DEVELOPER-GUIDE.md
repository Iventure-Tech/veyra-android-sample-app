# Veyra SDK for Android — Developer Guide

This document describes the public API exposed by the Veyra SDK on **Android**. Only the classes and methods documented here are supported API; anything else you can reach in the artifacts is internal and may change without notice.

## Overview

The Veyra SDK turns a phone into either side of a contactless payment:

- **SoftPOS (merchant side)** — accept payments: NFC tap acceptance, get-paid QR codes (merchant-presented), scanning customer payment QRs (consumer-presented), merchant registration, transaction history and receipts.
- **Wallet (customer side)** — make payments: account tokenisation ("add token"), token activation, NFC tap-to-pay, scan-to-pay, show-QR-to-pay, transaction history and receipts.

Three ways to ship it:

| Integration | Android artifact | Use when |
|---|---|---|
| **SoftPOS only** | `co.veyra:softpos-sdk` | Your app only accepts payments |
| **Wallet only** | `co.veyra:wallet-sdk` | Your app only makes payments |
| **Combined** | `co.veyra:veyra-sdk` | One app does both — never at the same time; the SDK enforces an exclusive mode |

Building for iOS? See the iOS guide in the iOS sample repo: https://github.com/Iventure-Tech/veyra-ios-sample-app.

A combined app is always in exactly one **mode** — none, receiving (SoftPOS) or paying (Wallet). The wallet HCE service component is enabled **only** while paying, so outside the Pay screen the device is NFC-inert as Veyra (a terminal detects nothing from Veyra; taps route to the user's default wallet instead), and payment does not require being the system default payment app. The mode switches **implicitly** as the user enters and leaves your get-paid and pay screens — see [Exclusive mode](#exclusive-mode-combined-apps).

> **iOS note:** tap **acceptance** on iPhone reads the customer's Android Veyra wallet over CoreNFC. Tap-to-**pay** (card emulation) is not available on iOS — Apple restricts card emulation — so the iOS wallet pays by QR (scan-to-pay and show-QR-to-pay).

---

## Requirements

| Requirement | SoftPOS / Combined | Wallet only |
|---|---|---|
| `minSdk` | **28** (Android 9) | **28** (Android 9) |
| `compileSdk` | 34 | 34 |
| NFC hardware | Required for tap acceptance | Required for tap-to-pay (QR rails work without) |
| Google Play services | Not required — the SoftPOS SDK performs no Play Integrity calls | Required for attested operations (add token, key refresh) |
| Screen lock | — | Required on the customer's phone to add a token — see [Screen lock and the token's payment keys](#screen-lock-and-the-tokens-payment-keys) |
| Permissions | `INTERNET`, `NFC`, `ACCESS_NETWORK_STATE`, location (merged from the SDK manifests; location is a *runtime* permission — ask for it before the first payment, see [Location](#location)) | `INTERNET`, `NFC`, `ACCESS_NETWORK_STATE`, `DETECT_SCREEN_CAPTURE` (merged); add location to your own manifest and ask for it before the first payment |

The SDK manifests merge everything they need into your app (permissions, the NFC feature flag, the wallet HCE service, backup-exclusion rules). Your app must add on `<application>`:

```xml
android:networkSecurityConfig="@xml/network_security_config"
```

(the config XML ships inside the SDK). **No NFC intent filters or tech-filter meta-data are needed** — tap acceptance uses reader mode, which delivers tokens via callback. In a combined app the HCE service's enabled state is owned by the SDK's mode manager — **never toggle `PaymentCardEmulationService` yourself**.

---

## Device evidence for fraud checks

From SDK 3.0.9, every call that starts or supports a payment, or adds a token, carries a block of
evidence about the phone. On the merchant's phone that is the tap, the customer-QR charge, the QR
create and registration; on the customer's phone, eligibility, add token, activation, key refresh,
scan-to-pay and show-QR. The SDK collects and sends it itself: there is nothing to call, and nothing
turns it off. On every call where the phone proves itself (all but eligibility), its hardware key signs
the evidence with the request, so it can't be altered on the way.

The fraud checks trust a phone that sends its evidence more than one that doesn't. A signal the SDK
can't read is sent as unavailable with its reason (`NOT_SUPPORTED_ON_PLATFORM`, `PERMISSION_DENIED`,
`TIMEOUT`, `NO_BASELINE` or `ERROR`), never guessed, and a missing signal counts against the payment.
Granting location is the one thing your app controls.

### What is sent

| Group | Signals |
|---|---|
| Phone and app | form factor (phone, tablet, watch or other), OS version, security patch level, OS build (fingerprint, type, tags), model, manufacturer, your app's id, version and build, its signing certificate digest, the SDK version, uptime; on token calls, when the app was first installed |
| Integrity | rooted (and what was found), emulator, debugger attached, a hooking framework in the process, developer options, USB debugging |
| Location | position, accuracy, age of the fix, provider, mock location (only with your app's location permission) |
| Network | network type (Wi-Fi, cellular), VPN active, the phone's public IP address; SIM state, country and operator code (mobile country and network code) |
| During the call | a phone or VoIP call in progress, screen mirroring or casting, accessibility services on (with their package names), another app drawing over your screen, a screen lock set |
| Per call | tap: the NFC exchange's duration and command count; customer-QR charge: time from scan to submit; scan-to-pay: time from scan to confirm, where the amount came from, how the customer confirmed, a screenshot taken while paying; key refresh: biometric enrolment changed, payments since the last refresh |

`NO_BASELINE` is normal: it means there was nothing yet to compare with (no touch seen yet, a first
key refresh). Android before 14 sends the screenshot signal as `NOT_SUPPORTED_ON_PLATFORM`.

### Location

The SDK never asks for a permission. It sends the phone's location when your app already holds it,
and `PERMISSION_DENIED` when it doesn't.

- **Declare it.** The SoftPOS SDK's manifest merges `ACCESS_FINE_LOCATION` and
  `ACCESS_COARSE_LOCATION`. A wallet-only app adds both to its own manifest.
- **Ask before the first payment or token added, with a short explanation first.** The use isn't
  obvious to the user, and Google Play asks for an in-app explanation before the prompt in that case.
  Ask for both permissions together, so Android 12 and later offer "precise" and "approximate". Never
  block the payment on the answer. The sample does this once, from its home screen, in
  [`LocationAsk.kt`](app/src/main/java/co/veyra/bank/LocationAsk.kt).
- **Precise is better.** The fraud checks compare where the merchant's and the customer's phones are,
  within a couple of hundred metres. Approximate location can be off by kilometres.
- **A fresh fix at payment start.** When a payment starts, and whenever the merchant's app comes to
  the foreground, the SDK asks Android for a current position (GPS when available) and gives up after
  2 seconds; the payment never waits for it. Without one, the last known position goes, with its age.

### Permissions the SDK merges for the evidence

| Permission | From | Why |
|---|---|---|
| `ACCESS_NETWORK_STATE` | both SDKs | network type and VPN state |
| `DETECT_SCREEN_CAPTURE` | wallet SDK | tells the SDK a screenshot was taken during scan-to-pay (Android 14 and later) |

Both are granted at install, with no prompt.

### The public IP lookup

A phone can't read its own public IP, so the SDK asks Cloudflare
(`https://www.cloudflare.com/cdn-cgi/trace`) at start, when the app comes to the foreground and when
the network changes, and keeps the answer for 5 minutes. It is the one request the SDK makes outside
your connection to Veyra, and a payment never waits for it. If your network allow-lists outbound
hosts, add `www.cloudflare.com`; if it is blocked, the IP goes as `TIMEOUT` or `ERROR`.

### Overlay detection

Android marks a touch when another app's window covers it, the trick behind tap-jacking. To see
that mark, the SDK wraps each activity window's `Window.Callback` with a pass-through: every event
reaches your callback unchanged, exceptions included. If you set your own `Window.Callback`, set it as
usual; the SDK wraps it again on the next resume. Only two times are kept, the last touch and the last
covered touch; nothing about where or what was touched.

### Payment evidence on a tap or customer QR

The customer's phone also proves itself on each payment. On a tap, and in the customer QR, the wallet
adds a short sealed record to the token data: the phone's evidence for this payment, signed by a key the
SDK makes for the token in the phone's secure hardware and sealed so only Veyra can open it. The
merchant's phone carries it unread; the SoftPOS SDK forwards it with the payment. Veyra checks the
signature and that it belongs to this payment, then uses it as it uses the rest of the evidence: a
payment whose evidence is missing or invalid is held to low-value purchases, and the two phones'
positions are compared.

- **Nothing to call.** The key is made when a token is added and renewed at each key refresh. A token
  added with an SDK before 3.0.9 carries no evidence until its next key refresh.
- **How the customer unlocked.** The evidence says whether the last authentication was a biometric or
  the screen lock, and how long ago, on Android 11 and later. The first tap after a token's key is made
  reports it as unknown.
- **Both sides need 3.0.9.** A merchant app on an older SoftPOS SDK ignores the record, and the payment
  goes ahead without evidence. Nothing to change in a tap or QR flow, and the record never slows a tap:
  it is built before the phone is presented.
- **What's in it:** the same facts as the table above (including location, when your app has it), the
  form factor, and the authentication method and age.

### Your privacy disclosures

Declare this in Google Play's Data safety form and your privacy policy, as data collected for fraud
prevention and security and sent to Veyra with the payment:

- location, precise or approximate, when your app has the permission;
- device and app information: model, OS build, app id and version, signing certificate digest;
- the phone's public IP address, which Cloudflare also sees when the SDK looks it up;
- the package names of accessibility services that are switched on;
- the device-state facts in the table above, which also travel, sealed, inside the token data of each
  tap and customer QR.

The SDK reads nothing on other apps' screens and nothing about their content.

---

## Getting the SDK

### Maven

The Veyra repository is **authenticated** — use the repository credentials issued to you at
onboarding (keep them out of version control, e.g. in a git-ignored properties file; the
sample app reads them from `veyra.properties`).

Register the repository in `settings.gradle` (`dependencyResolutionManagement`) or, on older
layouts, the `repositories` block of your root `build.gradle`:

```gradle
// settings.gradle
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven {
            url 'https://repo.veyra.co/releases'
            credentials {
                username = veyraRepoUsername   // from your onboarding pack
                password = veyraRepoPassword   // never commit these
            }
        }
        // Pre-release builds only, when Veyra asks you to verify a fix ahead of a release:
        // maven { url 'https://repo.veyra.co/snapshots' } (same credentials block)
    }
}
```

Then one dependency line — everything else resolves transitively:

```gradle
dependencies {
    implementation 'co.veyra:veyra-sdk:<version>'   // combined app
    // or: implementation 'co.veyra:softpos-sdk:<version>'   // softpos-only
    // or: implementation 'co.veyra:wallet-sdk:<version>'    // wallet-only
}
```

| Artifact | Contents | Min Android |
|---|---|---|
| `co.veyra:softpos-sdk` | SoftPOS SDK (pulls `veyra-core`, `veyra-kernel`, `veyra-common` transitively) | 28 |
| `co.veyra:wallet-sdk` | Wallet SDK (same transitive core) | 24 |
| `co.veyra:veyra-sdk` | Combined facade + exclusive mode manager; depends on both SDKs | 28 |
| `co.veyra:veyra-core` | Mode contract (`NfcMode`); no other dependencies | 24 |
| `co.veyra:veyra-common` | Shared infrastructure (`VeyraEnvironment`, `Bank`, the provider types, `VeyraError`, the outcome constants `ResponseStatus` / `OutcomeReason`, `VeyraLookup`, logging, token cache) | 24 |

There is deliberately **no fat AAR** — the combined offering is the thin `veyra-sdk` artifact that pulls the others transitively.

### Duplicate class errors

In SDK 3.0.9 and earlier, the SoftPOS library contained three classes outside the `co.veyra` package:
`a.a`, `b.a` and `b.b`. In an app with another library that has a class of the same name, the build
stops with a duplicate class error that names `softpos-sdk-android`. Update to 3.0.10 or later, where
every class in the Veyra libraries is under `co.veyra`. Nothing else changes in your app.

### File-based AARs

`implementation files(...)` resolves nothing transitively, so file-based deliveries are a bundle: the SDK AARs **plus** every runtime dependency, declared explicitly.

**1. Add the AARs** (bundle supplied by Veyra with each release):

```gradle
dependencies {
    // SoftPOS-only:
    implementation files('libs/softpos-sdk-release.aar')
    implementation files('libs/veyra-core-release.aar')
    implementation files('libs/veyra-kernel-release.aar')
    implementation files('libs/veyra-common-release.aar')
    // Wallet-only: swap softpos-sdk for wallet-sdk-release.aar (same core AARs).
    // Combined: all six — veyra-sdk-release.aar + both SDK AARs + the three core AARs.
}
```

**2. Add the required dependencies:**

```gradle
dependencies {
    // ── Shared (all integrations) ───────────────────────────────────────────
    implementation 'androidx.core:core-ktx:1.12.0'
    implementation 'androidx.appcompat:appcompat:1.6.1'
    implementation 'org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3'
    implementation 'org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.7.3'
    implementation 'org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3'
    implementation 'com.squareup.okhttp3:okhttp:4.12.0'
    implementation 'com.google.code.gson:gson:2.10.1'
    implementation 'io.opentelemetry:opentelemetry-sdk:1.47.0'
    implementation 'io.opentelemetry:opentelemetry-exporter-otlp:1.47.0'
    implementation 'io.opentelemetry:opentelemetry-exporter-sender-okhttp:1.47.0'

    // ── SoftPOS integrations ────────────────────────────────────────────────
    implementation 'androidx.lifecycle:lifecycle-runtime-ktx:2.6.2'
    implementation 'androidx.lifecycle:lifecycle-process:2.6.2'
    implementation 'com.google.android.gms:play-services-location:21.3.0'
    implementation 'org.bouncycastle:bcprov-jdk18on:1.76'
    implementation 'org.bouncycastle:bcpkix-jdk18on:1.76'
    implementation 'androidx.work:work-runtime-ktx:2.9.0'
    implementation 'com.google.zxing:core:3.5.2'

    // ── Wallet integrations ─────────────────────────────────────────────────
    implementation 'androidx.lifecycle:lifecycle-runtime-ktx:2.6.2'
    implementation 'com.squareup.okhttp3:logging-interceptor:4.12.0'
    implementation 'androidx.security:security-crypto:1.1.0-alpha06'
    implementation 'org.bouncycastle:bcprov-jdk18on:1.76'
    implementation 'androidx.datastore:datastore-preferences:1.0.0'
    implementation 'androidx.localbroadcastmanager:localbroadcastmanager:1.1.0'
    implementation 'androidx.work:work-runtime-ktx:2.9.0'
    implementation 'com.google.android.gms:play-services-wallet:19.2.1'
    implementation 'androidx.biometric:biometric:1.1.0'
}
```

**Note:** with Maven consumption none of this is needed — the dependencies resolve transitively from the one `co.veyra:*` line.

---

## Main entry points

### `VeyraSdk` (combined apps)

Facade for a combined SoftPOS + Wallet app. One `initialize` sets up both member SDKs, owns the exclusive mode and hands out the two SDKs. Package `co.veyra.sdk`.

```kotlin
val sdk = VeyraSdk.initialize(this, customerId, VeyraSdkConfig(softposConfig, walletConfig), provider)
val wallet  = sdk.wallet    // VeyraWalletSdk
val softpos = sdk.softpos   // VeyraSoftPOSSdk
```

**Methods:**

| Method | Parameters | Description |
|--------|------------|-------------|
| `initialize(activity, customerId, config, provider)` | `activity` — an `AppCompatActivity`; `customerId` — the customer your app has authenticated (the wallet sends it to Veyra on its token requests; see [Customers](#customers-signing-in-signing-out-switching)); `config` — `VeyraSdkConfig(softpos, wallet)`; `provider` — your `VeyraAssertionProvider` or `VeyraProxyProvider`, shared by both SDKs (see [Connecting to Veyra](#connecting-to-veyra)) | Installs the exclusive-mode arbiter, **sets up both SDKs** (SoftPOS and wallet) and signs `customerId` in for both. Neither SDK's NFC binds to `activity` (typically Home): each screen that pays or gets paid still calls its own SDK's `initialize` with itself, and that SDK's NFC follows that screen. Idempotent process singleton; always starts inert (no mode active). Must be called before either member SDK is used in a combined app, **on every launch** — see [Customers](#customers-signing-in-signing-out-switching). Throws `VeyraError` (`INVALID_CONFIGURATION`) when `customerId` is blank or the provider is unusable (naming the problem). |
| `signOut()` (static) | — | The customer has logged out: stops everything both SDKs run for them and drops every observer registration. Their tokens, keys, merchant and history stay on the device for when they sign in again. |
| `getInstance()` | — | The current instance, or `null` if not yet initialised. |
| `softpos` | — | The `VeyraSoftPOSSdk`, set up by `initialize`. Throws `VeyraError` (`NOT_CONFIGURED`) before `initialize` has been called. |
| `wallet` | — | The `VeyraWalletSdk`. Same behaviour. |
| `currentMode()` | — | The current exclusive mode (`NfcMode.NONE` / `SOFTPOS` / `WALLET`). Read-only observation for UI state. |

`VeyraSdkConfig` is a simple pair of the two SDK configs: `VeyraSdkConfig(softpos: VeyraSoftPosSdkConfig, wallet: VeyraWalletSdkConfig)`.

**The bypass rule:** with both SDKs on the classpath, initialising them *without* `VeyraSdk.initialize` leaves the app fail-closed — every NFC operation throws `VeyraError` (`INVALID_CONFIGURATION`). This is by design: a combined app that skipped the facade must fail loudly rather than risk receiving and paying at once. Standalone single-SDK apps are unaffected.

### `VeyraSoftPOSSdk` (merchant features)

Package `co.veyra.softpos.payment.sdk`. Process singleton; initialise on (or before) each screen that accepts payments, so reader arming binds to that screen's lifecycle.

```kotlin
val softpos = VeyraSoftPOSSdk.initialize(this, customerId, softposConfig, provider)
```

Every SoftPOS operation is called on this object — see [SoftPOS — accepting payments](#softpos-api) for the full list.

**Setup methods:**

| Member | Parameters | Description |
|--------|------------|-------------|
| `initialize(activity, customerId, config, provider)` | `activity` — `AppCompatActivity`; `customerId` — the customer your app has authenticated (SoftPOS never sends it off the device); `config` — `VeyraSoftPosSdkConfig`; `provider` — the same provider as the wallet's | Initialises (or re-binds) the singleton and signs `customerId` in. Idempotent; re-binds NFC reader + lifecycle to the new activity on every call. The same customer again changes nothing; a different customer stops the previous customer's work and opens the new customer's merchant and transactions. Throws `VeyraError` (`INVALID_CONFIGURATION`) when the provider is unusable, a different kind of provider is already in use in this process, or `customerId` is blank; the message names the problem. |
| `signOut()` (static) | — | The customer has logged out: stops every poll and watch the SDK runs for them and drops every observer registration. Their merchant and transactions stay on the device. Until the next `initialize` there is no merchant. |
| `getStoredMerchantData(context, customerId)` (static) | `context`; `customerId` | Init-free read of that customer's stored merchant — see [Merchant status](#merchant-registration-and-profile). |
| `isMerchantRegistered(context, customerId)` (static) | `context`; `customerId` | Init-free registration check for that customer. |
| `getInstance()` | — | Current instance or `null`. |
| `tap` | — | Token taps — [`tap.start`](#tapstart). |
| `cancelPayment(merchantOrderId)` | `merchantOrderId` — the order ID the payment was started with | Cancel a tap, customer-QR charge or get-paid QR create while its request is still on the phone. Returns a `CancelResult` at once — see [Cancelling a call](#cancelling-a-call). |

The reader arms on resume and disarms on pause automatically. If NFC is unavailable or off, the SDK shows its own prompt dialogs at initialise.

### `VeyraWalletSdk` (wallet features)

Package `co.veyra.wallet.sdk`. Process singleton. The environment is set **once at initialisation** and applies to all subsequent SDK calls.

```kotlin
val wallet = VeyraWalletSdk.initialize(context, customerId, walletConfig, provider, activity = this)
```

Every wallet operation is called on this object — `wallet.digitise(...)`, `wallet.getTokens()`,
`wallet.observeTapEvents { }` — under the same names as on iOS and React Native (see
[Wallet — making payments](#wallet--making-payments)).

**Methods:**

| Method | Parameters | Description |
|--------|------------|-------------|
| `initialize(context, customerId, config, provider, activity?)` | `context` — app context; `customerId` — the customer your app has authenticated (sent to Veyra on the wallet's token requests; see [Customers](#customers-signing-in-signing-out-switching)); `config` — `VeyraWalletSdkConfig`; `provider` — the same provider as SoftPOS's; `activity` — optional, pass it for automatic NFC activation | Initialises the singleton and signs `customerId` in. Idempotent — a repeat call re-binds the NFC lifecycle to the new activity. The same customer again changes nothing and downloads nothing; a different customer stops the previous customer's work and opens the new customer's tokens. Throws `VeyraError` (`INVALID_CONFIGURATION`) when `customerId` is blank, the provider is unusable, or a different kind of provider is already in use in this process; the message names the problem. |
| `signOut()` (static) | — | The customer has logged out: stops every loop, poll, worker and observer the SDK runs for them. Their tokens, keys, history and receipts stay on the device. Until the next `initialize` there are no tokens and a tap is answered "application not found". |
| `getInstance()` | — | Current instance or `null`. |
| `openPaySession(activity)` | `activity` — your pay screen | Arms tap-to-pay on the pay screen until `closePaySession`; returns a `PaySessionResult`. See [Arming and disarming tap-to-pay](#arming-and-disarming-tap-to-pay-pay-session). |
| `closePaySession()` | — | Disarms tap-to-pay at once — on cancel, on your own timeout, or when a single-Activity app navigates away from the pay screen. Any thread. |
| `isPaySessionOpen()` | — | `true` while a session opened with `openPaySession` is open. |
| `getTransactions(tokenUniqueReference, limit = 50)` | `tokenUniqueReference` — the token; `limit` — maximum rows | The token's transaction history, most recent first. Local read. See [`getTransactions`](#gettransactions). |
| `getPaymentApplicationInstanceId()` | — | This install's `payment_application_instance_id` — **SDK-generated** (`VYRA` + 32 hex chars), minted on first use, persisted install-scoped, never backed up, new on reinstall. Read-only; the app cannot set or regenerate it. |
| Every other wallet operation | | Add token, activation, tokens, payments, history, receipts and the `observe…` / `stopObserving…` pairs — see [Wallet — making payments](#wallet--making-payments). |

---

## Customers: signing in, signing out, switching

The SDK keeps everything it stores **per customer**: wallet tokens, payment keys, transaction history and receipts, the registered merchant and merchant transactions. One phone can be shared by several of your customers, and none of them sees another's data. Storage is named from a one-way hash of the `customerId` you pass, never the id itself. The wallet SDK also sends the id to Veyra on its token requests (adding a token, the eligibility check, token activation) as `customer_id`, so Veyra support can find a customer's requests when you raise a query. SDK logs only ever show it masked. SoftPOS never sends it.

Who is signed in is **your app's** to remember, not the SDK's. The SDK holds it only in memory, for the life of the process:

- **Pass the customer on every launch.** Call `initialize` with the authenticated customer's id each time your app starts (and on each screen that initialises an SDK, as today). Use a stable id from your own login — the same customer must always get the same id, or their data will not be found.
- **Same customer again — nothing happens.** Repeated `initialize` calls with the same id stop nothing and download nothing.
- **A different customer — the SDK switches.** The previous customer's work (key refreshes, status polls, pending-payment checks, background workers) is stopped, and the new customer's tokens and merchant are opened from the device.
- **Sign out with `signOut()`** (`VeyraWalletSdk.signOut()`, `VeyraSoftPOSSdk.signOut()`, or `VeyraSdk.signOut()` in a combined app). It stops every loop, poll, worker and observer for the customer. Their tokens, keys, history, merchant and transactions **stay on the device**: when they sign in again nothing is downloaded for a token that still has its keys, and a token without keys gets them in the background after sign-in.
- **Register observers again after `initialize`.** A sign-out and a switch to another customer both drop every observer registration (`softpos.observeTransactionResolved`, `softpos.observeMerchantStatusChanged`, and the wallet's `observeTransactionResolved`, `observeCreditConfirmation`, `observeTokenStatusChanged`, `observeTokenKeyStateChanged`, `observeTapEvents`, refusal handlers). Register them right after each `initialize` call that signs a customer in. The sample does this in `VeyraBank.ensureInitialized` (`PaymentEventLog.kt`) for the payment events (SoftPOS and wallet `observeTransactionResolved`, wallet `observeCreditConfirmation`) and logs each one under the tag `VeyraEvents` (`adb logcat -s VeyraEvents`).
- **Nobody signed in means no data.** After `signOut()`, and in a fresh process where your app has not called `initialize` yet (the app was killed, the phone restarted), there are no tokens and no merchant, and an NFC tap from a terminal is answered "application not found" — no payment is made. A wallet or SoftPOS call that needs the customer's data — tokens, payments, the stored merchant, transactions — throws `VeyraError` with `code = NOT_SIGNED_IN`; catch it to send the user to your sign-in. A request already on its way when the customer signs out still completes for that customer: its answer is kept with their data, and you hear about it when they sign in again. Initialise with the customer as soon as your app knows who they are.
- **The init-free reads take the customer.** `VeyraSoftPOSSdk.getStoredMerchantData(context, customerId)` and `VeyraSoftPOSSdk.isMerchantRegistered(context, customerId)` read that customer's merchant without signing anyone in.
- **Re-registering a merchant needs no clear.** A successful registration overwrites the customer's stored merchant.

```kotlin
// Your login succeeded (or the app starts with a remembered session):
val wallet = VeyraWalletSdk.initialize(context, session.customerId, walletConfig, provider, activity = this)
wallet.observeTokenStatusChanged { change -> /* ... */ }  // register again after every initialize

// Your customer logs out:
VeyraWalletSdk.signOut()
session.clear()
```

---

## Connecting to Veyra

You pass **one provider** to `initialize`, and it says how the SDK reaches the Veyra backend. The
same provider serves both SDKs. There is **no default**: which kind you implement is your decision
as the payment app provider. The types live in `co.veyra.common.providers` (`VeyraProvider`,
`VeyraAssertionProvider`, `VeyraProxyProvider`, `VeyraProviderType`, `VeyraRelayException`).

### Choosing a provider

| Provider | `providerType` | The SDK… | Choose it when |
|---|---|---|---|
| `VeyraAssertionProvider` | `AUTHENTICATION` | calls Veyra itself, with a token it obtains by exchanging a short-lived **assertion your backend signs** for the signed-in user | your backend can sign a JWT for the logged-in user (recommended) |
| `VeyraProxyProvider` | `PROXY` | calls **nothing** itself: every call is handed to your provider, which forwards it through **your backend** | you want all traffic through your own backend, or cannot run a signer |

**The interface you implement is the method.** Each interface supplies its `providerType` by
default, so you never set a mode: the SDK reads it from the provider you pass.

Rules that hold for every provider:

- **One provider for both SDKs.** Pass the same object to `VeyraSdk.initialize` and to each SDK's
  own `initialize`. Each SDK still keeps its own token cache and device key.
- **Exactly one kind.** `initialize` refuses, naming the problem: no provider; a provider that
  implements both interfaces; a `providerType` that contradicts the interface it implements; and a
  blank `clientId`. Both SDKs and `VeyraSdk` throw `VeyraError` with
  `code = INVALID_CONFIGURATION`. (Kotlin also refuses to compile a class that
  implements both, until it overrides `providerType` itself.)
- **One kind per process, with no fallback.** A `VeyraAssertionProvider` whose `assertion` returns
  nothing fails with `NOT_AUTHENTICATED`; the SDK never tries another method. Initialising again
  with the other kind throws `VeyraError` (`INVALID_CONFIGURATION`).
- **Initialise re-binds the provider.** The provider you pass on each `initialize` is the one the
  SDK uses from then on — background work included.
- **A call is never sent without credentials.** When the SDK cannot obtain a token the call fails
  with `NOT_AUTHENTICATED` and nothing is sent: a payment or an add token ends `NOT_SENT` with reason
  `NOT_AUTHENTICATED`, any other call `FAILED` with the same reason (no response code, nothing stored
  or polled) in both SDKs.
- Every backend call (token requests included) carries `X-Veyra-Sdk-Version` and
  `X-Veyra-Provider-Type` (your provider's `providerType`: `AUTHENTICATION` or `PROXY`).

### Implementing a provider

**`VeyraAssertionProvider`** — your client id, and one function that gets an assertion from your
backend. The SDK calls it only when it needs a new token:

```kotlin
class MyAssertionProvider(private val bank: MyBankApi) : VeyraAssertionProvider {
    override val clientId = "your-client-id"          // public, issued at onboarding

    /** A JWT from your backend for the signed-in user, or null when nobody is signed in. */
    override suspend fun assertion(audience: String, jkt: String): String? =
        bank.sdkAssertion(audience, jkt)               // POST {your backend}/sdk-assertion, your session
}
```

**`VeyraProxyProvider`** — one function, `send`. The SDK calls it for every backend call; the
envelope it passes names the HTTP method:

```kotlin
class MyProxyProvider(private val bank: MyBankApi) : VeyraProxyProvider {
    override suspend fun send(request: String) = bank.veyraProxy(request)
}
```

`bank.veyraProxy` sends the envelope to `POST {your API gateway}/issuertokengateway/v1/proxy` and returns
Veyra's body unchanged. On failure it throws `VeyraRelayException`, saying whether the request was
sent — see [the failure contract](#the-proxy-providers-failure-contract).

**Proxy flow.** For the proxy provider, **deploy the Veyra Issuer Token Gateway (ITG): it supports
proxying all SDK requests.** It obtains an access token from the Veyra token endpoint and calls the
Veyra API for you, so you write no proxy code of your own on the server:

```
Your app ── VeyraProxyProvider.send(envelope)
  │
  ├─▶ Your (issuer) API gateway / authorisation server
  │     POST /issuertokengateway/v1/proxy — checks your app's session,
  │     removes the /issuertokengateway/v1 context
  │
  ├─▶ Veyra Issuer Token Gateway (ITG)          POST /proxy
  │     ├─▶ Veyra token endpoint                 client-credentials grant (the ITG's own
  │     │                                        credentials) → access token, cached until expiry
  │     └─▶ Veyra API                            method + service path, query, headers, body,
  │                                              with Authorization
  │
  ◀── Veyra's status and body, unchanged (or 200 PROXY_FAILED from the ITG itself)
```

### Initialising with your provider

```kotlin
val provider = MyAssertionProvider(bankApi)                // or MyProxyProvider(bankApi)

val softposConfig = VeyraSoftPosSdkConfig.builder(VeyraEnvironment.TEST, paymentAppProviderId).build()
val walletConfig = VeyraWalletSdkConfig.builder(VeyraEnvironment.TEST, paymentAppProviderId, tokenRequestorId).build()

// A combined app: the facade sets up both SDKs; each payment screen then initialises its own SDK
// with itself, so that SDK's NFC follows it — the same provider each time.
VeyraSdk.initialize(activity, customerId, VeyraSdkConfig(softposConfig, walletConfig), provider)
VeyraSoftPOSSdk.initialize(activity, customerId, softposConfig, provider)
VeyraWalletSdk.initialize(context, customerId, walletConfig, provider, activity)
```

The sample has no mode setting either: `AppProvider.provider()` in
`app/src/main/java/co/veyra/bank/provider/AppProvider.kt` returns one provider, and to switch
you return a different one — exactly what your own app does. Its two backend providers,
`BankBackendAssertionProvider` and `BankBackendRelay`, are short and meant to be copied; each reads
only its own values from `veyra.properties` (the assertion provider: `veyra.clientId`,
`veyra.bankBackendBaseUrl`, `veyra.bankClientId` and `veyra.bankClientSecret`; the proxy provider:
`veyra.bankBackendBaseUrl`, `veyra.bankClientId` and `veyra.bankClientSecret`; both also log the
user in with `veyra.username`/`veyra.password`). `veyra.bankClientId`/`veyra.bankClientSecret` are your bank's **own**
OAuth client at its authorization server, not the Veyra client, and never reach the SDK: the
assertion provider's only Veyra credential is `veyra.clientId`. The sample ships
returning the proxy provider (`BankBackendRelay`), so the app holds no Veyra secret.

### Your bank backend — the two endpoints the sample calls

> **Signing the user in to your bank is your app's responsibility, not the SDK's.** The SDK never
> authenticates with your bank or its backend. It doesn't collect credentials, it doesn't obtain,
> refresh or end a bank session, and it doesn't call your login or token endpoints. It only asks your
> provider for what it needs: an assertion (`VeyraAssertionProvider`), or to send a request
> (`VeyraProxyProvider`). Your provider gets those using the session your app already holds. How the
> user signs in (password, biometrics, single sign-on, multi-factor), and how that session is stored,
> refreshed and revoked, is your app's own design. The sample's password-grant login, with credentials
> read from local config, is a demo stand-in only — not a pattern to ship.

`VeyraAssertionProvider` and `VeyraProxyProvider` each need one endpoint on **your** backend. Both
carry your app's **own** session: the sample logs in with `veyra.username`/`veyra.password` from `veyra.properties` — a password
grant at `{bankBackendBaseUrl}/oauth2/token` — and uses the returned access token; replace that with
your own login. Neither is a Veyra credential.

```
POST {your backend}/oauth2/token                           (VeyraAssertionProvider)
     RFC 8693 token exchange, form-encoded, your bank's client in HTTP Basic
     (veyra.bankClientId:veyra.bankClientSecret):
       grant_type=urn:ietf:params:oauth:grant-type:token-exchange
       subject_token=<your session>
       subject_token_type=urn:ietf:params:oauth:token-type:access_token
       requested_token_type=urn:ietf:params:oauth:token-type:jwt
       audience=<audience>
  →  200 {"access_token": "<compact JWT>", …}   401 when the session is refused (the provider returns null)

POST {your API gateway}/issuertokengateway/v1/proxy (VeyraProxyProvider)
     body: the SDK's envelope, unchanged, for every method
  →  your gateway checks the app's session, removes the `/issuertokengateway/v1` context and
     forwards the envelope to the Veyra Issuer Token Gateway (ITG) as `POST /proxy`
  →  the ITG gets an access token from the Veyra token endpoint with its own OAuth
     client credentials (held server-side; an API key is not accepted), calls the
     Veyra API (`service` + `path` with `method`, `query`, `headers` and `body`),
     and answers with Veyra's status and body unchanged
```

**Your authorization server signs** the assertion as a compact JWT, with the signing key held in an HSM or KMS:

**Required by Veyra — the minimum.** How you produce the assertion is up to you: your own
endpoint, your authorization server's token exchange (RFC 8693), or any identity provider. Veyra
checks only the following. An assertion that is missing any of them, or fails a check, is refused,
and the SDK reports `NOT_AUTHENTICATED`.

| Part | What to put in it | Why Veyra needs it |
|---|---|---|
| Signature (`alg`) | `ES256`, `ES384`, `PS256` or `RS256` (the ones agreed for your issuer), signed with a private key held in an HSM or KMS. Never `none` or an HMAC (`HS…`) algorithm | Veyra verifies it with your **public** key (your JWKS URI, or keys you registered). That proves the assertion came from you, and Veyra can never create one itself |
| `kid` (header) | The id of the signing key in your JWKS. It can be left out only if you publish exactly one key | Picks the key to verify with, so you can rotate: publish the new key, then start signing with it |
| `iss` | Exactly the issuer identifier registered with Veyra, character for character | Tells Veyra whose keys and rules apply. An unknown or disabled issuer is refused |
| `sub` | A stable, pairwise identifier for the signed-in user: the same value every time for that user. Never an account number, customer id, phone number or email | Veyra derives its own user id from `iss` + `sub`, so the same person is recognised across sessions and devices without you sharing who they are |
| `aud` | The `audience` the SDK passed to your provider (the Veyra API base URL: `https://api.uat.veyra.co` on `TEST`, `https://api.veyra.co` on `LIVE`), or the alias agreed at onboarding | Addresses the assertion to Veyra only, so no other service that trusts your key can accept it |
| `iat` | When you issued it, in seconds since the epoch | Must not be in the future (Veyra allows 60 seconds of clock difference). Together with `exp`, it bounds the assertion's life |
| `exp` | The expiry: at most your agreed maximum after `iat`, which is **5 minutes** unless agreed otherwise | Limits how long a leaked assertion could be used. An expired one is refused |
| `jti` | A new unique id for every assertion, e.g. a UUID | Veyra accepts each `iss` + `jti` only once, so a captured assertion can't be replayed |

**Optional:**

| Claim | What to put in it | Why |
|---|---|---|
| `cnf.jkt` *(recommended)* | Exactly the `jkt` the SDK passed to your provider | Binds the assertion to this device's key. If it's present, Veyra refuses the assertion unless it matches the key the SDK proves it holds, so a leaked assertion is useless on any other device. Veyra can make it mandatory for your issuer if you agree to that |
| `acr` | The authentication level of the user's session, from the values agreed at onboarding | Needed only if Veyra sets a minimum level for your issuer, e.g. to require multi-factor sign-in. Below the minimum, the assertion is refused |
| `nbf` | A not-before time | Honoured if present |

**Only the required claims above are mandatory.** `cnf.jkt`, `acr` and `nbf` are optional: include
`acr` only if Veyra has agreed a minimum sign-in level for your issuer. Any other claim is ignored.

**Device binding between your app and your backend is optional.** You don't have to bind the
assertion to the device, either with `cnf.jkt` or by using DPoP on your own `/sdk-assertion`
endpoint. Veyra accepts an unbound assertion that meets the minimum above. Either way, the SDK
always uses DPoP with Veyra: the access token it gets is bound to a key generated on this device
that cannot be exported. **What binding adds:** without it, an assertion that leaks in its few
minutes of life could be redeemed once by another device. With it, it can't be redeemed anywhere
else.

Issue it only for an authenticated session of the user it names, and rate-limit the endpoint. The
SDK calls the provider only when it holds no valid token (first call, expiry, or a token the server
refused), never more than once at a time. `jkt` is the thumbprint of this install's
proof-of-possession key; the access token is bound to that key, which is generated on the device
and cannot be exported (Android Keystore). Returning `null` or throwing fails the call with
`NOT_AUTHENTICATED` and sends nothing. `signOut` drops cached tokens but keeps the per-install key.

`audience` is the base URL of the Veyra API the SDK will redeem the assertion at
(`https://api.uat.veyra.co` on `TEST`, `https://api.veyra.co` on `LIVE`). **Check it before you
sign:** copy it into `aud` only when it is a Veyra base URL you expect for that environment, and
refuse anything else, so an assertion your backend signs can never be redeemed anywhere but Veyra.

**`/issuertokengateway/v1/proxy` receives the envelope (version 1, public API).** Each `request` your
proxy provider receives is one JSON string that says everything about the call:

```json
{ "version": 1,
  "service": "SOFTPOS",
  "method": "POST",
  "path": "/payment",
  "query": { "merchant_id": "…" },
  "headers": { "Content-Type": "application/json",
               "X-Veyra-Sdk-Version": "3.0.0",
               "X-Veyra-Provider-Type": "PROXY" },
  "body": "<the request JSON, as a string>" }
```

- `service` is the Veyra API the call is for: `WALLET` or `SOFTPOS`. It names the API, not your
  SDK — a wallet call to the payment API is `SOFTPOS`. Your proxy backend routes on it.
- `method` is the HTTP method the ITG uses towards Veyra. Because the envelope names it, the
  provider has a single `send` and every call goes to one endpoint.
- `path` is relative to that service — never a full URL, and without any API prefix.
- `query` is omitted when there is none (values are decoded). `body` is absent on `GET` and `DELETE`.
- New fields may be added under the same `version`; a breaking change bumps `version`.
- When your proxy backend itself cannot complete a call it answers `200` with
  `{"response_status": "PROXY_FAILED", "response_status_reason": "…", "never_sent": true|false}`.
  Return that body unchanged like any other: the SDK recognises it. `never_sent: true` ends the
  call as a refused connection does (below); `false` or absent, as a timeout does.
- **Return Veyra's response body exactly as Veyra returned it.** If Veyra answered with a non-200
  status, throw `VeyraRelayException(kind = OTHER, neverSent = false, httpStatus = <status>)` rather
  than inventing a body — the SDK treats it exactly as that status on a direct connection.

### The proxy provider's failure contract

A proxy provider signals failure by throwing `VeyraRelayException(kind, neverSent, httpStatus)`, and
**must say whether the request was sent**:

- `neverSent = true` **only** when the request provably never left the device — no network, or the
  connection was refused before anything was written. A payment or a digitisation then ends
  `NOT_SENT` / `SDK_UNABLE_TO_CONNECT` (retry with the same order ID); any other call ends `FAILED` /
  `SDK_UNABLE_TO_CONNECT`. When the kind is `NO_NETWORK` the reason is `NO_NETWORK_CONNECTION` instead.
- `neverSent = false` when it may have been delivered — a timeout, a dropped connection, a non-2xx
  answer, or whenever you cannot tell. The payment stays `PENDING` and the SDK reconciles it. **When
  in doubt, `false`**: it is the safe direction.
- `httpStatus` when your backend answered with a non-2xx status.
- **Any other exception** counts as `neverSent = false`, and so does a call that outlives the
  SDK's own timeout for that request.

The sample's `BankBackendRelay.classify` is the reference: `UnknownHostException` /
`NoRouteToHostException` → `NO_NETWORK`, never sent; `ConnectException` → `CONNECTION_REFUSED`,
never sent; `SocketTimeoutException` → `TIMEOUT`, may have been sent; anything else → `OTHER`, may
have been sent.

**Your proxy provider is called from background work too** — status polling, payment-key refresh, credit
confirmations and Android `WorkManager` jobs — not only from calls your app makes, so it must not
depend on a screen being up (the sample's holds no reference to any activity). If the OS
starts your process for background work before your app has initialised the SDK, there is no
provider: that cycle is skipped and nothing fails.

**What your backend can see.** Request and response bodies pass through your app and backend. Key
material is end-to-end encrypted to the device and payment proofs are MACed, so your backend cannot
read or forge either; it **can** read account and identity fields, and it could alter plain answers
such as a transaction status. That is acceptable only because you, the provider, already hold that
data. **Forward the bytes unmodified.** The SDK's log export does not go through your provider.

---

## Configuration

### `VeyraSoftPosSdkConfig` (SoftPOS)

> **Breaking change:** `builder(...)` now requires a `paymentAppProviderId` — the globally
> unique identifier issued to your organisation at onboarding, the same value your wallet
> configuration carries. The gateway links every merchant you register to it and resolves the
> acquirer id and MCC from it, so `acquirerId` no longer exists anywhere on the SoftPOS
> surface: not on this builder, and not on the registration form data.

```kotlin
val softposConfig = VeyraSoftPosSdkConfig.builder(
    VeyraEnvironment.TEST,
    paymentAppProviderId = "your-payment-app-provider-id",
)
    .enableNfc(true)
    .build()
```

**Builder parameters:**

| Parameter | Required | Description |
|-----------|----------|-------------|
| `environment` | **Mandatory** | `VeyraEnvironment.TEST` or `VeyraEnvironment.LIVE`. Determines the server host; set once, applies to all SDK calls. |
| `paymentAppProviderId` | **Mandatory** | Your payment app provider id, issued at onboarding (the same identifier as the wallet config's). Sent on merchant registration/update; the gateway resolves your acquirer id and MCC from it. Must not be blank. |
| `enableNfc(Boolean)` | Optional | Arm the NFC reader capability at init. Default `true`. |
| `requestTimeoutSeconds(Int?)` | Optional | The longest the SoftPOS SDK waits for one backend call, in seconds (5–60). Unset means 60 s. See [Request timeout](#request-timeout). |

That is the whole configuration. The merchant's identity — merchant id, name and location, category code, country code, terminal id — is not configurable: it comes from the merchant stored by [`register`](#register), so the terminal data always carries the merchant the gateway registered. The acquirer id is learned from the gateway's registration/update/status responses (resolved from your payment app provider) and stored with the merchant; it is never app-supplied.

### `VeyraWalletSdkConfig` (Wallet)

```kotlin
val walletConfig = VeyraWalletSdkConfig.builder(
    VeyraEnvironment.TEST,
    paymentAppProviderId = "your-provider-id",
    tokenRequestorId = "50100000001",
)
    .appVersion("1.2.0")
    .recommendationStandardVersion("1.0")
    .allowedAcquirerIds(listOf("ACQ001"))
    .allowedMerchantIds(listOf("MERCHANT01"))
    .enableNfc(true)
    .build()
```

**Builder parameters:**

| Parameter | Required | Description |
|-----------|----------|-------------|
| `environment` | **Mandatory** | `VeyraEnvironment.TEST` or `LIVE`. |
| `paymentAppProviderId` | **Mandatory** | Your payment-app provider identifier, assigned by Veyra. Sent in every tokenisation and eligibility request. |
| `tokenRequestorId` | **Mandatory** | Token requestor ID assigned by the scheme. |
| `enableNfc(Boolean)` | Optional | Enable NFC/HCE at init. Default `true`. |
| `appVersion(String)` | Optional | App version sent in digitise requests (falls back to your package version). |
| `recommendationStandardVersion(String)` | **Required before digitising** | Standard version for the tokenisation recommendation (e.g. `"1.0"`). Digitise throws if unset. |
| `allowedAcquirerIds(List<String>)` | Optional | Provision context: acquirer IDs to restrict the token to. |
| `allowedMerchantIds(List<String>)` | Optional | Provision context: merchant IDs to restrict to. |
| `requestTimeoutSeconds(Int?)` | Optional | The longest the wallet SDK waits for one backend call, in seconds (5–60). Unset means 60 s. See [Request timeout](#request-timeout). |
| `requireAdditionalQrAuthenticationPrompt(Boolean)` | Optional | Default `true`: show the authentication sheet before every QR payment. `false` skips it when the phone's secure hardware confirms a recent unlock. See [Skipping the sheet after a recent unlock](#skipping-the-sheet-after-a-recent-unlock). |

> **Note:** there is **no** `paymentApplicationInstanceId` parameter. The SDK generates and persists an install-scoped instance ID itself and sends it on every eligibility/digitise request — read it via `getPaymentApplicationInstanceId()`. A restricted provision-context dimension that a payment then falls outside of is declined by the server.

### Request timeout

Both configs take an optional `requestTimeoutSeconds`: the longest the SDK waits for one call to
the Veyra backend, start to finish (connecting, sending and waiting for the answer). Each SDK
uses its own value, so a combined app can give SoftPOS and the wallet different timeouts.

```kotlin
val softposConfig = VeyraSoftPosSdkConfig.builder(VeyraEnvironment.TEST, paymentAppProviderId)
    .requestTimeoutSeconds(20)
    .build()
val walletConfig = VeyraWalletSdkConfig.builder(VeyraEnvironment.TEST, paymentAppProviderId, tokenRequestorId)
    .requestTimeoutSeconds(30)
    .build()
```

- **Allowed values: 5 to 60.** Anything else makes `initialize` throw a `VeyraError`
  with `INVALID_CONFIGURATION`, naming the value and the range. The SDK never adjusts the value.
- **Not set:** 60 seconds, for every call.
- **It is the limit for the whole call.** Connecting, sending and waiting for the answer all
  count towards the same limit, so a call never takes longer than the value you set.
- **It applies to every backend call the SDK makes,** including the token request and calls
  through a `VeyraProxyProvider` (your backend's relay is given the same time limit). It does not
  change the NFC tap timeouts or the token-activation wait.
- **A payment that runs out of time is pending, not failed.** The request may already have
  reached the server, so the payment ends `PENDING` (`68` / `NO_RESPONSE_RECEIVED`) and the SDK
  checks the result later. A shorter timeout gives the user an answer sooner, but more payments
  will be pending rather than final. A longer one gets more final answers on a slow network,
  but the user waits longer.

### `VeyraEnvironment`

One shared enum for both SDKs (`co.veyra.common.VeyraEnvironment`), with the same name as on iOS and React Native.

| Value | Description |
|-------|-------------|
| `TEST` | Test / staging servers. A provider is required at `initialize`. |
| `LIVE` | Production servers. A provider is required at `initialize`. |

Server hosts and endpoint paths are resolved by the SDK from the environment — you never supply URLs.

### Device type

**Detected, not configured** — the SDK detects the device form factor itself (Wear OS →
`WATCH`, smallest screen width ≥ 600dp → `TABLET`, otherwise `MOBILE`) and reports it in
digitise requests. There is no configuration parameter for it.

---

## Exclusive mode (combined apps)

A combined app is always in exactly one mode: **none**, **receiving** (SoftPOS) or **paying** (Wallet). The SDK manages this for you:

- **Claims are automatic.** Each SDK claims its mode while its screen is in the foreground and releases it on leaving — and each also claims at the point of use (arming a tap payment, activating the wallet token). This rides the SDKs' lifecycle observers.
- **Inertness is guaranteed by the SDK.** Whenever a screen that doesn't claim a mode reaches the foreground (your home screen, a deep link, back out of a nested flow), the SDK drops the process to inert by itself — there is no mode API to call and nothing for your app to guard. `currentMode()` is available read-only for UI state.
- **Starts inert, never persisted.** The mode derives from the foreground screen; the app always starts with no mode active — even after being killed mid-payment.
- **Atomic.** The outgoing capability is fully torn down before the incoming one arms. A merely-armed (untapped) tap payment is cancelled automatically on a switch; a genuinely mid-flight payment refuses the switch instead.
- **NFC-inert outside paying.** The wallet HCE component is enabled only while paying; otherwise a terminal cannot select a token from the device at all, and taps route to the user's system-default wallet — never Veyra. The wallet HCE vibrates once on a successful tap and twice on decline/error, from the SDK itself.

**Cross-mode refusals.** Payments claim their mode at the point of use, so the only way a claim is refused is while the *other* mode's payment is genuinely mid-flight — the payment then ends `NOT_SENT` / `MODE_REFUSED` (e.g. `softpos.tap.start` during a wallet payment). Treat it as "finish or cancel the current payment first" and prompt the user. **This never occurs in a standalone single-product app.**

---

## SoftPOS API

Every SoftPOS call is on the SoftPOS object — `softpos` below is the `VeyraSoftPOSSdk` that `initialize` returned (or `VeyraSdk.softpos` in a combined app). The names are the same on iOS (`VeyraSoftPOS.shared`) and React Native (`softpos`). All callbacks and tap events are delivered on the main thread.

The calls fall into five groups, each opening with a table of its calls:

- [Merchant registration and profile](#merchant-registration-and-profile)
- [Tap to accept](#tap-to-accept)
- [QR (MPM and CPM)](#qr-mpm-and-cpm)
- [Transactions and receipts](#transactions-and-receipts), then [Retrying a payment safely](#retrying-a-payment-safely) and [Looking up a payment](#looking-up-a-payment)
- [Observers](#observers)

With no merchant stored, every operation that needs one answers with the reason `MISSING_MANDATORY_CONFIG` and never throws for it: a payment (`tap.start`, `chargeCustomerQr`, `createPaymentContext`) ends `NOT_SENT` (nothing was sent; the order id is unused); `refreshStatus`, `activate`, `deactivate` and `updateMerchant` end `FAILED`; the lookups `getTransactionStatus` and `getCreditConfirmation` carry it as `failureReason`.

Moving from 3.0.0? See [Migrating from 3.0.0 (SoftPOS)](#migrating-from-300-softpos) for the calls and
[Migrating from 3.0.0 — type and field names](#migrating-from-300--type-and-field-names) for the types.

### Merchant registration and profile

| Call | What it does | Returns |
|---|---|---|
| [`register(registration: MerchantRegistration, callback)`](#register) | Registers the merchant on this device (`MerchantType.PERSONAL` or `BUSINESS`) and persists it for the signed-in customer. | `MerchantRegistrationResult` to the callback |
| [`getBanks(callback)`](#getbanks) | Fetches the NUBAN settlement banks for the registration/update bank picker. | `SettlementBankList` to the callback |
| [`updateMerchant(update: MerchantUpdate, callback)`](#updatemerchant) | Updates the stored merchant's profile. | `MerchantStatusResult` to the callback |
| `activate(callback)` / `deactivate(callback)` | Activate / deactivate the stored merchant on the backend. The callback always gets an answer: `APPROVED` with `merchantId` / `merchantStatus`; `FAILED` (e.g. `MERCHANT_NOT_FOUND`); `PENDING` (sent, no usable answer — read the status before trying again). Nothing sent is also `FAILED`, with the reason: `MISSING_MANDATORY_CONFIG` when no merchant is stored, `NO_NETWORK_CONNECTION` when offline. | `MerchantStatusResult` to the callback |
| `refreshStatus(callback)` | Read the stored merchant's backend status now and answer it (the SDK also polls it periodically while your app is foregrounded). Call at the activation moment. `APPROVED` with `merchantStatus` (also stored — a change fires [`observeMerchantStatusChanged`](#observers)); `FAILED` / `MISSING_MANDATORY_CONFIG` when no merchant is stored; otherwise why it could not be read (`NO_NETWORK_CONNECTION`, …). A read: never `PENDING`. | `MerchantStatusResult` to the callback |
| `isRegistered()` | `true` when a complete merchant (ID, terminal, name, acquirer, MCC, country) is stored on this device. | `Boolean` |
| `getStoredMerchantData()` | The merchant persisted by the last successful registration (all profile fields + backend-assigned ones), or `null`. | `StoredMerchant?` |
| `getStoredMerchantId()` | Convenience read: the stored merchant's ID. | `String?` |
| `hasStoredMerchant()` | Convenience read: whether a merchant is stored (it may still lack a field a payment needs — gate payments on `isRegistered()`). | `Boolean` |
| `isMerchantActive()` | `true` when the last known backend status is `ACTIVE` (a stored merchant with no status yet counts active; no merchant stored is `false`). Payments are refused for inactive merchants. | `Boolean` |
| **`VeyraSoftPOSSdk.getStoredMerchantData(context, customerId)`** (static) | Init-free form of `getStoredMerchantData()`: that customer's persisted merchant — e.g. for pre-filling or merchant-type checks before any payment screen exists. | `StoredMerchant?` |
| **`VeyraSoftPOSSdk.isMerchantRegistered(context, customerId)`** (static) | The `isRegistered()` check for `customerId` **without initialising the SDK** — no lifecycle binding, no NFC arming, nobody signed in. Gate your Home screen's Get-paid entry on this (initialise the SDK only on payment screens). | `Boolean` |

A device must have a **registered, active merchant** before it can accept payments. Registration persists the merchant on the device for the signed-in customer (SDK-owned storage, kept across sign-out, cleared on uninstall); the backend assigns the merchant ID, terminal ID and category code.

There is no call to clear the stored merchant: a successful registration overwrites it, and when the customer logs out call `VeyraSoftPOSSdk.signOut()` — see [Customers](#customers-signing-in-signing-out-switching).

---

#### `register`

Register the merchant on this device. `merchantType` says which kind: `MerchantType.PERSONAL` or `MerchantType.BUSINESS`. The BVN is optional for both when your payment app provider is registered as the account issuer (otherwise the gateway refuses with `BVN_REQUIRED`); a business merchant requires a CAC number. All other fields are mandatory for both, except `addressLine2` and `walletAccountId`.

```kotlin
val registration = MerchantRegistration(
    merchantType = MerchantType.PERSONAL,
    merchantName = "Ada's Store",
    emailAddress = "ada@example.com",
    phoneNumber = "+2348012345678",
    addressLine1 = "12 Marina Road",
    city = "Lagos", state = "Lagos",
    countryCode = "0566",                  // ISO 3166-1 numeric, 4 digits
    accountNumber = "1234567890",          // settlement NUBAN account
    institutionCode = "000000",            // from getBanks
    bvn = "12345678901",                   // optional only if your provider is the account issuer
    cacNumber = null,                      // business merchants only
    walletAccountId = null                 // optional
)
softpos.register(registration) { response ->
    when (response.responseStatus) {
        ResponseStatus.APPROVED -> {
            // Registered — merchant persisted on device; response.merchantId, response.terminalId,
            // response.merchantCategoryCode assigned by the backend. Unlock your Get-paid flow.
        }
        // Sent, no usable answer: the merchant may exist. Call refreshStatus { } before registering again.
        ResponseStatus.PENDING -> showHint("Still checking — please wait")
        // FAILED — the gateway refused a field, or it was refused on the phone / offline:
        // responseStatusReason names it, e.g. ACCOUNT_NUMBER_REQUIRED, NO_NETWORK_CONNECTION.
        else -> showError(response.message ?: response.responseStatusReason ?: "Registration failed")
    }
}
```

**`MerchantRegistration` fields:**

| Field | Required | Description |
|-------|----------|-------------|
| `merchantType` | **Mandatory** | `MerchantType.PERSONAL` or `MerchantType.BUSINESS`. |
| `merchantName` | **Mandatory** | Trading name shown on receipts. |
| `emailAddress` | **Mandatory** | Contact email. |
| `phoneNumber` | **Mandatory** | Contact phone (E.164). |
| `addressLine1` / `city` / `state` | **Mandatory** | Trading address. |
| `addressLine2` | Optional | Second address line. |
| `countryCode` | **Mandatory** | ISO 3166-1 numeric, 4-digit zero-padded (`"0566"`). |
| `accountNumber` | **Mandatory** | Settlement NUBAN account number. |
| `institutionCode` | **Mandatory** | Settlement bank's institution code (from `getBanks`). |
| `bvn` | Conditional (both types) | 11-digit BVN, for a personal or a business merchant. Optional when your payment app provider is registered as the account issuer; otherwise the backend refuses with `BVN_REQUIRED`. Blank is sent as absent. |
| `cacNumber` | Business only | CAC registration number. A business without one is refused `FAILED` / `CAC_NUMBER_REQUIRED` before anything is sent. |
| `walletAccountId` | Optional | The merchant's wallet account id; stored verbatim by the gateway and echoed on responses. |

**`MerchantRegistrationResult` fields:** `responseStatus` + `responseStatusReason` (the outcome — branch on these), `success: Boolean` (the same fact as `responseStatus == "APPROVED"`), `merchantId`, `terminalId`, `merchantCategoryCode`, `countryCode`, `acquirerId` (resolved by the gateway from your payment app provider — the SDK stores it and uses it on payments), `paymentAppProviderId`, `walletAccountId`, `merchantStatus`, `message`. A missing field is refused on the phone as `FAILED` with the field's reason (`MERCHANT_NAME_REQUIRED`, `CAC_NUMBER_REQUIRED`, …), and the gateway's own refusals come back `FAILED` too — nothing throws except a [setup error](#1-setup-errors-thrown).

---

#### `getBanks`

Fetch the NUBAN settlement banks for the registration/update bank picker.

| Parameter | Required | Description |
|-----------|----------|-------------|
| `callback` | **Mandatory** | `(SettlementBankList) -> Unit` — `responseStatus` `APPROVED` with `banks`, or `FAILED` with `responseStatusReason` (`NO_NETWORK_CONNECTION`, …) and an empty list. A read, so never `PENDING`: retrying as is is always safe. Each `Bank` has `slug`, `name`, `institutionCode`. |

```kotlin
softpos.getBanks { response ->
    if (response.responseStatus != ResponseStatus.APPROVED) {
        showError(response.message ?: "Could not load banks (${response.responseStatusReason})")
        return@getBanks
    }
    showBankPicker(response.banks)   // pass the chosen bank's institutionCode to registration
}
```

---

#### `updateMerchant`

Update the stored merchant's profile (terminal ID, MCC and the gateway-resolved acquirer id are preserved; the response re-states them and the SDK refreshes its stored copy). `MerchantUpdate` has the same fields as `MerchantRegistration` without `merchantType` and `cacNumber`; all are required except `addressLine2`, `walletAccountId` and `bvn`. Leaving `bvn` out keeps the stored one; when your payment app provider is not registered as the account issuer, an update that would leave the merchant with no BVN is refused `FAILED` / `BVN_REQUIRED`.

```kotlin
softpos.updateMerchant(
    MerchantUpdate(
        merchantName = "Ada's Store", emailAddress = "ada@example.com",
        phoneNumber = "+2348012345678", addressLine1 = "12 Marina Road",
        city = "Lagos", state = "Lagos", countryCode = "0566",
        accountNumber = "1234567890", institutionCode = "000000",
        walletAccountId = null,   // optional: stored verbatim by the gateway when supplied
        bvn = null,               // optional: supply or replace the BVN; null keeps the stored one
    )
) { response ->
    when (response.responseStatus) {
        ResponseStatus.APPROVED -> showSaved(response.merchantStatus)  // stored copy already refreshed
        ResponseStatus.PENDING -> showHint("Still checking — read the merchant again before retrying")
        else -> showError(response.message ?: response.responseStatusReason ?: "Update failed")  // FAILED (refused, or not sent)
    }
}
```

`MerchantStatusResult` (the same type `refreshStatus`, `activate` and `deactivate` answer): `responseStatus`, `responseStatusReason`, `message`, plus on `APPROVED` the gateway's `merchantId`, `merchantStatus`, `terminalId`, `acquirerId`, `paymentAppProviderId`, `walletAccountId`. No stored merchant ends `FAILED` / `MISSING_MANDATORY_CONFIG`.

---

### Tap to accept

| Call | What it does | Returns |
|---|---|---|
| [`tap.start(request: TapRequest, onEvent: (TapEvent) -> Unit)`](#tapstart) | Arms the reader for one sale and reports every step on `onEvent`, ending with exactly one `TapEvent.Result`. | `Unit` — the outcome arrives as `TapEvent.Result(result: TapResult)` |
| `TapRequest(amountMinorUnits, currency = "566", merchantOrderId)` | The sale to take: amount in minor units, currency, your order id. Checked by `tap.start`, not when built. | — |
| `TapEvent` | `CardDetected`, `CardContactLost`, `UnsupportedCard`, `CardReadingComplete`, `SendingRequestOnline`, `ReceivingOnlineResponse`, `Result`. | — |
| `isTransactionInProgress()` | A token is being read or the payment is online. | `Boolean` |
| `isAwaitingCardTap()` | The reader is armed and no token has been presented yet. | `Boolean` |
| [`cancelPayment(merchantOrderId: String)`](#cancelling-a-call) | Cancels the payment with that order ID; a tap still on the phone ends with a `NOT_SENT` / `CANCELLED` result. | `CancelResult` |

#### `tap.start`

Arm the reader for one sale and wait for the customer's tap. Everything that happens arrives as a `TapEvent` on one closure, ending with exactly one `TapEvent.Result`. **Non-terminal events keep the reader armed** — mirror a physical terminal: an unsupported token or lost contact shows a transient hint on the same waiting screen; only the result (approved / declined / pending / failed / not sent) ends the payment.

**The screen stays awake while a payment is live.** From the moment a tap payment starts until it
ends or is cancelled (waiting for a token, reading it, and contacting the bank), the SDK keeps
your get-paid screen on, because a phone whose screen has gone off cannot read a token. With no
payment running, the screen sleeps as usual. If your activity already keeps its screen on, the SDK
leaves that setting alone.

```kotlin
val request = TapRequest(
    amountMinorUnits = 32500L,                         // MINOR units: ₦325.00
    merchantOrderId = "ORDER-42",                      // required: YOUR order id, never a key
)                                                      // currency defaults to "566"; a tap is a purchase

// The transaction reference is minted by the SDK — read it back off the result
// (`result.merchantTransactionReference`) and key your receipts and lookups off that.

softpos.tap.start(request) { event ->                  // main thread
    when (event) {
        TapEvent.CardDetected -> showHint("Card detected — hold steady")
        TapEvent.UnsupportedCard -> showHint("Card not supported — try another card")  // stays armed
        TapEvent.CardContactLost -> showHint("Hold the card steady")                    // stays armed
        TapEvent.CardReadingComplete, TapEvent.SendingRequestOnline, TapEvent.ReceivingOnlineResponse -> showProcessing()
        is TapEvent.Result -> handleResult(event.result)   // final. Combined apps: a wallet payment in flight ends NOT_SENT / MODE_REFUSED.
    }
}
```

**`TapEvent`** — the same events, with the same names, on iOS and React Native:

| Event | Final? | Meaning |
|---|---|---|
| `CardDetected` | No | A token entered the field; reading started — show "processing". Keep Cancel visible: the payment can still be cancelled until its request is sent (see [Cancelling a call](#cancelling-a-call)). |
| `CardContactLost` | No — **stays armed** | Contact lost before the token could be read; show "hold steady" and wait for a re-tap. |
| `UnsupportedCard` | No — **stays armed** | A non-payment target or unreadable token (another phone, a transit token); show "token not supported, try another". |
| `CardReadingComplete` | No | The token has been read; the customer can take it away. |
| `SendingRequestOnline` / `ReceivingOnlineResponse` | No | The online request is going out / the answer is arriving. |
| `Result(result: TapResult)` | **Yes** — exactly once | The outcome. Branch on `result.responseStatus` (`APPROVED` / `ACCEPTED` / `DECLINED` / `FAILED` / `PENDING` / `RETRY` / `NOT_SENT`). A request refused before arming (amount not positive, blank order id, bad currency, no merchant stored — `MISSING_MANDATORY_CONFIG` —, merchant inactive or incomplete) arrives at once as a `NOT_SENT` result naming the reason. Nothing about a payment throws; only a [setup error](#1-setup-errors-thrown) does. |

**Credit confirmation** for an approved sale is not a tap event: register [`softpos.observeCreditConfirmation`](#observers) once (it fires for sales on every rail, possibly long after the tap). **Recommended pattern — wait on the result screen:** when an approved `TapResult` carries `isCreditConfirmationSupported == true`, show a status line on the payment-result screen ("Confirming credit with merchant bank…") and flip it from the observer — "Funds received by merchant bank" on `RECEIVED`, "Bank credit could not be confirmed" only on the final give-up (see the sample's `GetPaidActivity`). For an approved **merchant-QR** sale the settle itself can't say whether confirmation is supported (its rail carries no credit fields — the SDK learns them from the transaction-status rail moments later), so watch the stored row (`getTransaction(ref)`) for `isCreditConfirmationSupported` / `creditConfirmationStatus` instead, as the sample does. **The polling is SDK-owned and app-scoped, never screen-scoped**: leaving the result screen changes nothing — the SDK keeps polling while the app runs, persists the answer onto the stored row, and any transaction view re-reading the store shows the updated state on return.

**Holding the result screen (your app's decision, never the SDK's).** A terminal outcome is a destination, not a notification. The sample holds its result page for **60 seconds** — approved, declined, pending and failed alike — with **Done** visible for the whole hold and dismissing immediately to the get-paid screen; when the hold expires the page returns Home on its own. The single exception is an approved sale whose `isCreditConfirmationSupported` is (or later becomes) `true`: **cancel** the hold so the page cannot vanish while the merchant's bank is still being asked, show "Confirming credit with merchant bank…", and start a **fresh 60 seconds** once the confirmation is on screen (the merchant-QR rail learns the flag moments after the settle, so the cancel can happen while the hold is already running). The non-terminal events above (`UnsupportedCard`, `CardContactLost`) are not results — they hold nothing and dismiss nothing: the waiting screen stays up, armed for a re-tap. How long a result stays up and what dismisses it are app concerns end to end — the SDK has no concept of a screen and supplies no duration, and dismissing a screen never stops its app-scoped credit polling.

**`TapRequest`:**

| Field | Required | Description |
|-----------|----------|-------------|
| `amountMinorUnits` | **Mandatory** | **Minor units** (`Long`), e.g. ₦325.00 → `32500L`. Must be > 0, or the tap ends `NOT_SENT` / `INVALID_REQUEST`. |
| `currency` | Optional | ISO 4217 numeric, 3–4 digits (`"566"` or `"0566"`). **Defaults to `"566"`.** |
| `merchantOrderId` | **Mandatory** | **Your** order / basket / invoice id for this sale (`String`, non-blank, at most 255 characters). A blank one ends `NOT_SENT` / `INVALID_REQUEST`, before anything is sent. Stored and echoed by the gateway and shown on the transaction detail and receipt, on your side and on the paying wallet's. **One order id per sale, kept across all its attempts:** an order can have several attempts, and the same order id can be used again until the order is paid or possibly paid. The gateway refuses a new attempt — `94` / `FAILED` / `DUPLICATE_MERCHANT_ORDER_ID`, with the attempt holding the order in `originalPayment` — only while the order is `APPROVED`, `ACCEPTED` or `PENDING`. After `DECLINED`, `FAILED`, `RETRY` or `NOT_SENT`, retry under the **same** order id. See [The merchant order ID](#the-merchant-order-id). |

Nothing is checked when a `TapRequest` is built; `tap.start` checks it and answers a bad one with a `NOT_SENT` result.

> **The transaction reference is not yours to supply.** The SDK mints it
> (`{terminalId}-YYYYMMDDHHmmssSSS`) so the gateway can guarantee it is unique per merchant. Read it
> off `result.merchantTransactionReference`
> and key receipts, status lookups and credit confirmation off **that**. An app that keeps generating
> its own is keying those lookups on a value no gateway has ever seen. Use `merchantOrderId` for your
> own identifier instead — and note the two differ in kind: the reference identifies *an attempt*, the
> order id identifies *your sale*, which is why a retry gets a new reference but keeps the order id.

To cancel a payment, call `softpos.cancelPayment(merchantOrderId)` with its order ID — the tap then ends with a `NOT_SENT` / `CANCELLED` result if it was still on the phone. See [Cancelling a call](#cancelling-a-call).

---

### QR (MPM and CPM)

| Call | What it does | Returns |
|---|---|---|
| [`createPaymentContext(amountMinorUnits, currency = "566", merchantOrderId, onExpired = null)`](#createpaymentcontext) (`suspend`) | Merchant-presented QR (MPM): creates a gateway-signed payment context for the stored merchant; render its payload as the QR. `onExpired` fires once when the QR lapses. | `PaymentContextQr` |
| [`contextStatus(txRef: String)`](#contextstatus) (`suspend`) | Asks the gateway once for the QR's state. **Not needed while a QR is on screen:** the SDK checks a displayed QR by itself and writes each answer onto the sale's stored row, so your screen reads the row (`getTransaction(txRef)`) instead. | `VeyraLookup<PaymentContextStatus>` |
| `cancelQrExpiry()` | Stops the expiry watch `createPaymentContext` armed (call on settle and on screen teardown). | `Unit` |
| [`inspectCustomerQr(payload: String)`](#inspectcustomerqr) | Customer-presented QR (CPM): decodes and validates a scanned payload. Nothing is sent. | `CustomerQrInspection` |
| [`chargeCustomerQr(scanned: ScannedCustomerQr, merchantOrderId: String)`](#chargecustomerqr) (`suspend`) | Charges the confirmed customer QR for the amount it carries. | `CustomerQrChargeOutcome` |

#### Get paid by QR (merchant-presented)

The merchant keys the amount, the SDK creates a **gateway-signed payment context**, and your app renders the returned payload as a QR for the customer's wallet to scan. Poll the context until it settles.

##### `createPaymentContext`

`softpos.createPaymentContext(amountMinorUnits, currency = "566", merchantOrderId, onExpired = null)` — a `suspend` call, for the **stored merchant** (there is no merchant id parameter).

| Parameter | Required | Description |
|-----------|----------|-------------|
| `amountMinorUnits` | **Mandatory** | Sale amount in minor units. |
| `currency` | Optional | ISO 4217 numeric (e.g. `"566"`; leading zeros accepted). **Defaults to `"566"`.** |
| `merchantOrderId` | **Mandatory** | Your order id for the sale — the same rules as on a tap (non-blank; reusable until the order is paid or possibly paid). Several QRs may carry the same order id until one of them is paid. |
| `onExpired` | Optional | Fired **once, on the main thread**, when the QR reaches its expiry — blank or replace the code so it can't be scanned once lapsed (a dimmed QR is still machine-readable). A new create supersedes the watch; `cancelQrExpiry()` stops it. |

Always returns a `PaymentContextQr` — never `null`, never a throw for anything that happens to the request. Check `created` (or `responseStatus == "APPROVED"`) first: then `txRef` (the sale's reference: the key to its stored row), `mpmPayload` (**render this string verbatim as the QR**), `expiry` (ISO-8601) and `kid` are set. Otherwise `txRef` and `mpmPayload` are `null` and `responseStatus` / `responseStatusReason` say why:

| `responseStatus` | Typical reasons | What to do |
|---|---|---|
| `FAILED` | `DUPLICATE_MERCHANT_ORDER_ID`, `MERCHANT_NOT_FOUND`, `AMOUNT_REQUIRED`, `INVALID_REQUEST`, `DEVICE_NOT_REGISTERED` | The gateway refused it. Fix the reason and create it again with the same order id (`DEVICE_NOT_REGISTERED`: this phone is not the merchant's registered device — update the merchant from it first). For a duplicate, the order is already paid or a payment for it is still being confirmed (`originalPayment` says which) — don't take another payment for it |
| `PENDING` | `NO_RESPONSE_RECEIVED`, `UPSTREAM_ERROR` | Sent, no usable answer, so there is no QR to show. Create a new QR (the same order id is fine — no payment was taken) |
| `NOT_SENT` | `NO_NETWORK_CONNECTION`, `INVALID_REQUEST` (blank order id), `NOT_AUTHENTICATED`, `MISSING_MANDATORY_CONFIG` (no merchant stored — register first) | Nothing was sent. Fix the reason and create it again with the **same** order id |

##### `contextStatus`

**Do not poll while the QR is on screen. The SDK does.** From the moment `createPaymentContext` answers, the SDK checks the QR with the gateway by itself, as often as the gateway tells it to, across every screen, and writes each answer onto the sale's stored row. Your QR screen re-reads that row with `softpos.getTransaction(txRef)` (a read of the phone's own store: nothing is sent; the sample reads it once a second) and shows what it says:

| The stored row | What happened | What the screen does |
|---|---|---|
| `status` `PENDING`, `isQrClaimed` `null` or `false` | Nobody has claimed the QR (`false`: a wallet claimed it, its payment was never sent to the bank, and the QR is payable again) | Keep the QR on screen |
| `status` `PENDING`, `isQrClaimed` `true` | **A wallet has claimed the QR and its payment has no outcome yet.** Nobody else can pay this code | **Take the QR down** and show "payment pending"; keep reading the row |
| `status` `ACCEPTED` | The customer was debited and the credit is queued. Not final | Take the QR down and show "payment accepted" (see [An `ACCEPTED` payment](#an-accepted-payment-the-customer-is-debited-the-credit-is-still-to-come)); keep reading the row |
| `status` `APPROVED` / `DECLINED` / `FAILED` | The payment ended | Take the QR down; result screen (and receipt when approved) |
| No row (`getTransaction` returns `null`) | The QR expired unpaid. An expired QR is never recorded | Blank the QR (your `onExpired` callback has usually done so already) and offer a new one |

`isQrClaimed` (`Boolean?`) is on `MerchantTransaction` for merchant-QR sales: `true` once a wallet has claimed the QR, `false` when that claim was released, `null` while no claim has been seen (and on every other rail). A claimed-pending page that later reads `isQrClaimed` `false` (or no row) tells the merchant nothing was charged and offers a new QR.

`softpos.contextStatus(txRef)` (`suspend`) is still there for a **single, on-demand** question: it answers a `VeyraLookup<PaymentContextStatus>`, the QR's status in `value`, or a `failureReason` (`NO_NETWORK_CONNECTION`, `UPSTREAM_ERROR`…) when the request could not be made; it never throws. States: `PENDING` (QR live) → `IN_FLIGHT` (a wallet claimed it) → `APPROVED` / `DECLINED` (settled — `responseCode` carries the rail outcome) or `EXPIRED`. Convenience: `isSettled` (`APPROVED || DECLINED`), `isApproved`. Never call it on a timer: that only repeats the requests the SDK already sends.

```kotlin
val created = softpos.createPaymentContext(
    amountMinorUnits = amountMinorUnits,     // currency defaults to "566"
    merchantOrderId = "ORDER-42",            // required: YOUR order id for this sale
    onExpired = { blankQr(); showHint("This payment code has expired — start a new payment") },
)
if (!created.created) {
    // FAILED / PENDING / NOT_SENT — see the table above. Keep the order id for the next try,
    // unless the reason is DUPLICATE_MERCHANT_ORDER_ID (the order is paid or being confirmed).
    showError(created.message ?: created.responseStatusReason ?: "Could not create payment QR")
    return
}

renderQrPayload(created.mpmPayload!!)        // encode the string verbatim into a QR bitmap
val txRef = created.txRef!!
// Watch the stored row. A local read: the SDK does the asking.
while (isActive) {
    delay(1000)
    val row = softpos.getTransaction(txRef)
    when {
        row == null -> { blankQr(); break }                       // expired unpaid
        row.status == "ACCEPTED" -> { hideQr(); showAccepted(); /* keep watching for the final status */ }
        row.status in setOf("APPROVED", "DECLINED", "FAILED") -> {
            softpos.cancelQrExpiry()
            showResult(approved = row.status == "APPROVED", code = row.responseCode)
            break
        }
        row.isQrClaimed == true -> { hideQr(); showPending() }    // claimed, no outcome yet
        // else: unclaimed. The QR stays up.
    }
}
// teardown (screen leave): softpos.cancelQrExpiry()
```

#### If the same QR is scanned again

A merchant QR pays **once**. The first scan that reaches the gateway claims the QR **for the token
that paid it**. **A later scan never charges again.** If the **same token** scans it again, it is
answered from that first payment; what it gets depends on how the first payment ended (table below).
A **different token** is refused (see [A different token scans a used QR](#a-different-token-scans-a-used-qr)).

| First payment ended | The QR afterwards (`softpos.contextStatus(txRef)`) | The same token scans it again |
|---|---|---|
| `APPROVED` | `APPROVED`: paid | Answered with the first payment's approval and transaction id. Nothing new is sent to the bank. |
| `DECLINED` or `FAILED` | `DECLINED`: used | Answered with the first payment's refusal (same code and reason). Nothing is sent to the bank. To try again, show a **new QR** for the same order id. |
| `RETRY` (the gateway never sent it to the bank) | Back to `PENDING` while unexpired; `EXPIRED` after | A new payment, as if the first had not happened. Once the QR has expired: `RETRY` / `12` / `QR_EXPIRED`. |
| `NOT_SENT` (refused on the phone) | Unchanged: `PENDING` | A new payment. The gateway never saw the first one. |
| `PENDING` (outcome not known yet) or `ACCEPTED` (debited, credit queued) | `IN_FLIGHT`: locked | Answered with the first payment's current status (`PENDING` until it resolves) and transaction id. It is **not** paid again. |

##### A different token scans a used QR

While the QR is claimed by another token, whether that payment is still in progress or has already
ended (`APPROVED`, `DECLINED`, `FAILED`, `PENDING` or `ACCEPTED`), a scan with any other token is
refused: `RETRY` / `12` / `QR_ALREADY_USED`, message "Payment context already used". Nothing is
sent to the bank, nothing is charged, and nothing about the other customer's payment is returned.
The refused token's history records the attempt as not sent to the bank. Ask the merchant for a new
QR.

Once a QR is free again (the first payment ended `RETRY` or `NOT_SENT` and the QR has not
expired), any token can pay it.

**When a `PENDING` payment resolves**, the gateway updates the QR. Approved becomes
`APPROVED`; declined or failed becomes `DECLINED`. If it turns out the payment was never
sent to the bank, the QR goes back to `PENDING` (or `EXPIRED`) and can be paid again. Until
then the QR stays locked, so an unknown outcome can never lead to a second debit.

What this means for your app:

- **Merchant (the stored row, `softpos.getTransaction(txRef)`).** While a wallet holds the QR
  (`IN_FLIGHT`) the row reads `isQrClaimed` `true`: take the QR down and show "payment pending".
  If that payment ended `RETRY` the QR is payable again and the row reads `isQrClaimed` `false`:
  tell the merchant nothing was charged and show the QR again or a new one. On `DECLINED`, the
  QR can't be paid again.
  Create a new QR with `createPaymentContext` for the same order id. That is allowed after a decline,
  failure or retry; it is refused with `94` / `DUPLICATE_MERCHANT_ORDER_ID` only while the order
  is `APPROVED`, `ACCEPTED` or `PENDING`.
- **Wallet (`wallet.payScannedContext`).** Most `RETRY` answers leave the QR payable, so the customer can pay
  it again. Four mean that **this QR can't be paid as presented**; ask the merchant for a new code
  instead: `12` / `QR_EXPIRED` (the QR expired), `12` / `QR_ALREADY_USED` (the QR was already
  used), `13` / `AMOUNT_MISMATCH`, and `30` / `INVALID_REQUEST` (its payload was not valid).

---

#### Charge a customer QR (consumer-presented)

The customer shows a payment QR from their Veyra wallet; the merchant scans it, **confirms the QR's own amount** (the amount is bound inside the QR's cryptogram — it is never keyed on the merchant side), and charges.

##### `inspectCustomerQr`

`softpos.inspectCustomerQr(payload)` — decode and validate a scanned payload. Returns a `CustomerQrInspection` and never throws: `responseStatus == "APPROVED"` with the scanned QR in `qr`, or `FAILED` / `INVALID_REQUEST` when the payload is not a Veyra payment QR — show a transient hint and stay armed for another scan; it is not a terminal failure. Nothing is sent either way.

| `CustomerQrInspection.qr` | Fields |
|---|---|
| `ScannedCustomerQr` | `maskedCard` (the customer's token, last four only: `"•••• 1234"` — display it), `amountMinorUnits` (the QR's own amount — confirm, never re-key), `currencyCode` (ISO 4217 numeric, three digits, e.g. `"566"`), `cardholderName` (the paying token's display name, e.g. `AFRIGO ****1234` — the same value a tap presents; **display only**, it rides outside the QR's cryptogram, so never branch a payment decision on it; null when the QR carries none) |

The token's token data stays inside `ScannedCustomerQr`: pass the object to `chargeCustomerQr` unchanged.

##### `chargeCustomerQr`

`softpos.chargeCustomerQr(scanned, merchantOrderId)` (`suspend`) — charge the confirmed QR synchronously over the standard payment rail. A tampered payload or altered amount declines at the server.

```kotlin
val inspection = softpos.inspectCustomerQr(text)
val scanned = inspection.qr
if (inspection.responseStatus != ResponseStatus.APPROVED || scanned == null) {
    showHint("Not a payment code — try again"); return   // FAILED / INVALID_REQUEST: stay armed
}
confirmScreen(scanned.amountMinorUnits, scanned.currencyCode, "Card ${scanned.maskedCard}")
// on merchant confirm:
lifecycleScope.launch {
    val response = softpos.chargeCustomerQr(scanned, merchantOrderId = "ORDER-42")
    // Branch on the status, never on responseCode. The SDK minted the reference; take it from
    // the response for the receipt lookup.
    when (response.responseStatus) {
        ResponseStatus.APPROVED -> showApproved(response.merchantTransactionReference)
        // The QR was used: a new attempt is a new scan — under the same order id, unless the
        // reason is DUPLICATE_MERCHANT_ORDER_ID (the order is already paid or still being confirmed).
        ResponseStatus.DECLINED, ResponseStatus.FAILED ->
            showDeclined(response.message, response.responseStatusReason)
        // Nothing was charged — NOT_SENT never reached Veyra, RETRY reached it but was not sent to
        // the bank: fix the reason, charge the SAME scanned QR with the SAME order id.
        ResponseStatus.NOT_SENT, ResponseStatus.RETRY -> offerRetry(response.responseStatusReason)
        // Debited, credit queued — not final. No receipt yet; wait for APPROVED before releasing goods.
        ResponseStatus.ACCEPTED -> showAccepted(response.message)
        else -> showProcessing(response.merchantTransactionReference)  // PENDING — never re-charge
    }
}
```

`chargeCustomerQr(scanned, merchantOrderId = …)` returns `CustomerQrChargeOutcome`: the response triple — `responseCode` (the wire literal: display it, never branch on it), `responseStatus` (a `String`, never null: `APPROVED` / `ACCEPTED` / `DECLINED` / `FAILED` / `PENDING` / `RETRY` / `NOT_SENT` — **branch on this**; `PENDING` means the outcome is unknown, so never re-charge) and `responseStatusReason` — plus `approved` (`responseStatus == APPROVED`), `message`, `transactionId`, `merchantTransactionReference` (**the SDK-minted reference — fetch the receipt with `getReceipt(it)`**), `merchantOrderId` echoed back, `creditTransactionId`, `isCreditConfirmationSupported` and `originalPayment` (on `DUPLICATE_MERCHANT_ORDER_ID` only). It always returns: a device that is offline ends `NOT_SENT` / `NO_NETWORK_CONNECTION` and records nothing; a charge that left but got no usable answer ends `PENDING` (`68` / `06`) and is recorded and resolved by the SDK.

> **A customer QR pays only once.** If the scanned QR was already used for a payment, by this
> merchant or any other, the charge ends `RETRY` / `12` / `QR_ALREADY_USED`. Nothing was sent to the
> bank, nothing was charged, and nothing about the earlier payment is returned. Ask the customer to
> show a new QR, then charge it with the same order id.

> **The order id is required on every merchant payment** — tap (`TapRequest.merchantOrderId`),
> customer QR (`chargeCustomerQr(scanned, merchantOrderId)`) and merchant QR
> (`createPaymentContext(…, merchantOrderId, …)`). Omitting it does not compile; a blank value ends
> `NOT_SENT` / `INVALID_REQUEST` before anything is sent. Pass `merchantOrderId` by name, as above.

---

### Transactions and receipts

| Call | What it does | Returns |
|---|---|---|
| [`getTransactions(limit: Int = 50)`](#gettransactions--gettransaction-softpos) | The payments this device took, most recent first, all rails. Local, no network. | `List<MerchantTransaction>` |
| [`getTransaction(merchantTransactionReference: String)`](#gettransactions--gettransaction-softpos) | One stored transaction. | `MerchantTransaction?` |
| [`getReceipt(merchantTransactionReference: String)`](#getreceipt) | The receipt for one transaction, with a receipt QR the customer's wallet can scan. | `MerchantReceipt?` |
| [`paymentStatus(merchantOrderId: String)`](#looking-up-a-payment) (`suspend`) | The status of an order across all its attempts and rails, by your order ID. | `VeyraLookup<OrderPaymentStatus>` |
| [`refreshTransactionStatus(merchantTransactionReference: String)`](#refreshtransactionstatus) (`suspend`) | Asks the gateway about one `PENDING` or `ACCEPTED` transaction now and updates the stored row. | `VeyraLookup<MerchantTransaction>` |
| [`refreshCreditConfirmation(merchantTransactionReference: String)`](#refreshcreditconfirmation) (`suspend`) | Asks now whether an approved sale's funds reached the merchant's bank and updates the stored row. | `VeyraLookup<MerchantTransaction>` |
| [`getTransactionStatus(merchantTransactionReference: String, transactionDate: String)`](#gettransactionstatus) (`suspend`) | The gateway's own record of one of the stored merchant's transactions. | `VeyraLookup<List<TransactionStatus>>` |
| [`getCreditConfirmation(creditTransactionId: String, amountMinorUnits: Long)`](#getcreditconfirmation) (`suspend`) | Asks, by credit id, whether the merchant's bank has received a sale's funds. | `VeyraLookup<CreditConfirmation>` |

The SDK records every payment it takes — tap, get-paid QR and customer-QR charge — locally at its terminal outcome, so history needs no backend round trip.

#### `getTransactions` / `getTransaction` (SoftPOS)

```kotlin
val transactions = softpos.getTransactions()            // most recent first, all rails; limit = 50
val lastFive = softpos.getTransactions(limit = 5)
val tx = softpos.getTransaction(reference)              // or null
// MerchantTransaction: merchantTransactionReference, amountMinorUnits, status (a String, as the
// gateway stated it: APPROVED / ACCEPTED / DECLINED / PENDING / FAILED / RETRY), responseCode, responseStatusReason (the stated
// cause, e.g. "INSUFFICIENT_FUNDS" — display, never parse), transactionTime, currencyCode,
// transactionId, merchantOrderId (your own order/basket id as supplied on the charge — your
// reconciliation key back to your POS/till, null on sales that carried none; receipts and
// status refreshes key off merchantTransactionReference),
// cardholderName (EMV 5F20 as the card presented it — null on QR-MPM),
// rail ("TAP" / "QR_MPM" / "QR_CPM"), railLabel ("Tap" / "QR" / "Scan"),
// creditTransactionId (the merchant-bank credit's identifier — null unless approved and
// supported), isCreditConfirmationSupported (true ⇒ the SDK is polling the confirmation rail
// for this sale — a result screen should show "confirming credit…" until the status resolves;
// on MPM rows it can be null for a few seconds after the settle while the SDK learns it),
// creditConfirmationStatus ("RECEIVED" once the merchant's bank confirmed the
// funds, "UNABLE_TO_CONFIRM" only as the 30-day give-up; null while unconfirmed — show
// nothing or "not confirmed yet", never "not received"),
// isQrClaimed (merchant QR only: true once a wallet has claimed the QR, false when that claim
// was released and the QR is payable again, null while no claim has been seen)
```

Each row records the rail that actually took the payment. Display `railLabel` — the SDK derives it
so the same rail reads identically on Android, iOS and React Native, and an unrecognised rail code
passes through unchanged rather than being shown as some other rail. Branch on `rail`, not on the
label.

`PENDING` means the outcome is not yet known (the SDK keeps polling and updates the stored row); `ACCEPTED` means the customer was debited and the credit to the merchant's bank is queued: not final, checked by the SDK exactly like a pending row, and it becomes `APPROVED`, or `FAILED` with `CREDIT_FAILED` when the credit fails and the debit is reversed; `FAILED` means the gateway received the payment and could not perform it; `RETRY` means the gateway received it but did not send it to the bank, so nothing was charged. A `RETRY` attempt **is recorded** — it is a real attempt, with the gateway's code and reason — and is final, never polled. A payment that ended `NOT_SENT` never reached the gateway and is **not recorded** — there is no history row for it. Hide receipt affordances while a row is `PENDING` or `ACCEPTED`.

**Each attempt is its own row.** A sale retried after `RETRY` (or another token after a decline) leaves one row per attempt, each with its own `merchantTransactionReference` and the **same** `merchantOrderId`. To show a sale's history, group the rows by `merchantOrderId`; to say what happened to the order, apply [the order's status rule](#an-orders-status-comes-from-all-its-attempts) to the group — or ask the SDK with [`paymentStatus(merchantOrderId)`](#looking-up-a-payment), which also sees attempts made on another phone.

**How the SDK waits for a `PENDING` or `ACCEPTED` row.** You do not have to poll, schedule anything, or keep a screen open: the SDK asks on its own, across every screen, while your app is in the foreground. **The gateway sets the pace.** Every status answer carries a poll table: bands by the time since the payment's status last changed, how often to ask in each band, a jitter, and when to stop asking. An issuer can have its own table; the SDK follows the one each answer carries, so a change to the table needs no SDK or app update. Each payment is timed from **when its status last changed**, and the wait is counted from when the previous answer came back, so the SDK never has two checks out for one payment. Each wait is spread by the table's jitter, so phones don't ask in step.

A phone that has never had an answer uses the SDK's built-in table; after that it uses the last table it saved. The built-in table, with 10% jitter, stops asking 30 days after the payment:

| Since the last status change | The SDK checks every |
|---|---|
| under 3 minutes | 5 s |
| 3–10 minutes | 20 s |
| 10–30 minutes | 2 minutes |
| 30 minutes–5 hours | 10 minutes |
| 5–24 hours | 1 hour |
| after that | once a day |

**When a check fails.** With no network, the SDK waits the normal gap and asks again. On a `429` it waits as long as the gateway's `Retry-After` says. On any other failure or a timeout, the gap doubles with each failure in a row, up to 8 times the normal gap, and goes back to normal on the next answer or when the app returns to the foreground. A failed check never restarts the clock and never changes the row. A payment handed to a person for reconciliation is checked at most every 2 minutes.

**In the background.** The SDK doesn't ask while your app is in the background. When the app returns to the foreground, every open payment is checked once at once, and a payment its table had stopped is asked once more, so a stop the gateway has since lengthened picks it up again. `observeTransactionResolved` fires when a check finds `ACCEPTED` (or the payment's own answer was `ACCEPTED`) and again at the final status, so your app needs no polling loop of its own.

**Stopping is not an outcome.** When the table's stop is reached (30 days by default) the row keeps whatever status it has — still `PENDING`, which is still true — and the SDK simply takes it off the poll list. It never writes `FAILED`, `DECLINED` or any other verdict of its own: only the backend decides what a payment was. The same holds for an `ACCEPTED` row. So treat a long-`PENDING` row as *unresolved*, not as failed, however old it is.

**Let the merchant ask on demand — `refreshTransactionStatus`.** The SDK checks a pending transaction for you on the schedule above, and **stops after 30 days**. Polling never invents an outcome — a row that ages out simply stops being asked about and stays `PENDING`. Expose **`refreshTransactionStatus`** in your UI so the merchant can ask on demand, which is the route for anything still pending after the window closes.

A failed poll — device offline, gateway unreachable, an unreadable answer — changes nothing at all: the SDK backs off and asks again, and the row is left exactly as it was. "We could not reach the server" is never recorded as "the payment failed".

#### `refreshTransactionStatus`

```kotlin
// suspend — call from a coroutine. Never throws for anything that happens to the check.
val refresh: VeyraLookup<MerchantTransaction> = softpos.refreshTransactionStatus(reference)
when {
    refresh.failureReason != null ->           // the check could not be made; the row is unchanged
        showNote(if (refresh.failureReason == OutcomeReason.NO_NETWORK_CONNECTION) "You're offline" else "Couldn't check now")
    refresh.value?.status == ResponseStatus.PENDING -> showNote("Still processing")
    refresh.value?.status == ResponseStatus.ACCEPTED -> showNote("Still accepted — waiting for approval")
    else -> render(refresh.value)              // settled: re-render the detail
}
```

`VeyraLookup<MerchantTransaction>`: `value` (the stored row as it now stands — updated when the check
was made, unchanged when not; `null` if this device has no row for the reference), `failureReason`
(`null` when the check was made; otherwise why not — `NO_NETWORK_CONNECTION`, `SDK_UNABLE_TO_CONNECT`,
`NOT_AUTHENTICATED`, `NO_RESPONSE_RECEIVED`, `UPSTREAM_ERROR`, …), `message`, and `checked`
(`failureReason == null`).

The on-demand counterpart to `getTransaction`, which only reads what the device already knows. It
asks the gateway about that one transaction now and writes the answer into the same local store the
background sweep writes, so an on-demand check and a background check can never disagree.

- **Show it only while the row is `PENDING` or `ACCEPTED`.** A settled row has nothing to ask, and offering the
  action implies the outcome might still change. Hide it the moment the row is terminal.
- **It works past the 30-day window**, and on a row the sweep never had on its list — that is what it
  is for.
- **It is not a way to force an outcome.** A payment that is still unsettled answers `PENDING` (or `ACCEPTED`) again.
  Show a brief "still processing" note; do not retry in a loop.
- **A failed lookup never changes the payment.** When the check itself cannot be made, the result
  carries a `failureReason` (e.g. `NO_NETWORK_CONNECTION` when the device is offline) beside the
  unchanged row. Show a short note and leave the row pending; that is the correct handling, not an
  error state on the transaction. A lookup is a read, so retrying it is always safe.
- **No SDK-side throttle.** Disable your button while a call is in flight, as the sample does.

#### `refreshCreditConfirmation`

The SDK checks for beneficiary credit confirmation on the same schedule, timed from the approval, and
**stops after 30 days**, finalising the row as `UNABLE_TO_CONFIRM` — which means "we stopped asking",
never "the funds were not received". Expose **`refreshCreditConfirmation`** in your UI so the merchant
can ask on demand; it works after the window closes, and a later `RECEIVED` replaces the give-up state.

**Check `isCreditConfirmationSupported` on the transaction first.** Not every merchant's bank is on
this rail. `true` means the SDK is polling and you may offer the manual check; `false`/`null` means
there is nothing to ask — do not call it, and show no credit UI for that transaction. Offer the
action only while

```kotlin
tx.status == ResponseStatus.APPROVED &&
    tx.isCreditConfirmationSupported == true &&
    tx.creditConfirmationStatus != "RECEIVED"
```

```kotlin
// suspend — call from a coroutine. Returns a VeyraLookup<MerchantTransaction>, like refreshTransactionStatus.
val refresh = softpos.refreshCreditConfirmation(reference)
when {
    refresh.failureReason != null -> showNote("Couldn't check now")          // row unchanged
    refresh.value?.creditConfirmationStatus == "RECEIVED" -> render(refresh.value)
    else -> showNote("Not confirmed yet")                                     // never "not received"
}
```

- **A row outside that predicate is a no-op**, not an error: no request is made and the unchanged row
  comes back. The gateway refuses the same cases, so the SDK does not spend a round trip being told.
- **It works past the 30-day window**, including on a row already stamped `UNABLE_TO_CONFIRM` — that
  is the case it exists for. A later `RECEIVED` replaces the give-up; nothing ever replaces
  `RECEIVED`.
- **Only a confirmation is written.** An answer of `UNABLE_TO_CONFIRM`, or one this SDK version does
  not recognise, leaves the row exactly as it was — "not confirmed **yet**", never "not received".
- **Settlement only.** Nothing on this path can change `status`, `responseCode` or
  `responseStatusReason`. A credit answer says whether the money reached your bank, not what the
  payment did.
- **It writes the store and fires `observeCreditConfirmation`**, exactly as the background sweep does —
  both go through the same write — so a manual check and a swept one are indistinguishable once
  stored, and your existing observer needs no change.
- **A failed check changes nothing.** When it cannot be made the result carries a `failureReason`
  (e.g. `NO_NETWORK_CONNECTION` when the device is offline) beside the unchanged row. Leave the credit
  line reading "not confirmed yet".
- **No SDK-side throttle.** Disable your button while a call is in flight, as the sample does.

#### `getReceipt`

Build the receipt for one transaction, including a **receipt QR the customer's Veyra wallet can scan** to store its own copy.

```kotlin
val receipt = softpos.getReceipt(reference) ?: return  // null: unknown ref / no merchant stored / not final yet
receiptView.render(receipt.merchantName, receipt.merchantAddress, receipt.totalAmountFormatted, receipt.maskedToken)
val qrBytes = Base64.decode(receipt.qrCodeBase64, Base64.DEFAULT)     // ready-made 512×512 PNG
receiptQrImage.setImageBitmap(BitmapFactory.decodeByteArray(qrBytes, 0, qrBytes.size))
```

The receipt comes with a ready-made QR image (`qrCodeBase64`) and carries `transactionHash` — the join key the customer wallet verifies against before storing the receipt.

No receipt exists while a payment is `PENDING` or `ACCEPTED`: `getReceipt` returns `null` then. Don't offer **Show receipt** until the outcome is final. Only `APPROVED`, `DECLINED` and `FAILED` payments have a receipt; `RETRY` has none.

#### `getTransactionStatus`

The gateway's own record of one of the stored merchant's transactions — for reconciliation tooling that wants the gateway's view rather than the phone's. For a pending row in your history, prefer [`refreshTransactionStatus`](#refreshtransactionstatus), which also updates the stored row.

```kotlin
// suspend. A read: never throws (except a setup mistake).
val result: VeyraLookup<List<TransactionStatus>> = softpos.getTransactionStatus(reference, transactionDate = "2026-10-13")
if (!result.checked) showNote("Couldn't ask the gateway (${result.failureReason})")
else result.value?.firstOrNull()?.let { show(it.responseStatus, it.responseCode) }   // empty: the gateway has no record
```

`VeyraLookup<List<TransactionStatus>>`: `value` (the gateway's records for the reference — at most one; `null` when it could not be asked; each a `TransactionStatus` with `merchantTransactionReference`, `amountMinorUnits`, `responseCode`, `responseStatus`, `responseStatusReason`, …), `failureReason` (`null` when asked; `MISSING_MANDATORY_CONFIG` when no merchant is stored, `NO_NETWORK_CONNECTION` offline, …), `message`, `checked`. `transactionDate` (`YYYY-MM-DD`) is accepted for parity with iOS and React Native and is not sent — the gateway matches on the reference.

#### `getCreditConfirmation`

Ask, by credit id, whether the stored merchant's bank has received an approved sale's funds. The SDK already asks this itself and reports through [`observeCreditConfirmation`](#observers); for a row in your history, prefer [`refreshCreditConfirmation`](#refreshcreditconfirmation), which also updates the stored row.

```kotlin
// suspend. A read: never throws (except a setup mistake).
val result: VeyraLookup<CreditConfirmation> = softpos.getCreditConfirmation(tx.creditTransactionId!!, amountMinorUnits = tx.amountMinorUnits)
if (result.checked && result.value?.status == "RECEIVED") showFundsReceived()
```

`VeyraLookup<CreditConfirmation>`: `value` (the bank's answer — a `CreditConfirmation` with `creditTransactionId`, `status`, `amountMinorUnits`, `creditedAt`, `bankReference`; `null` when it could not be asked), `failureReason` (`MISSING_MANDATORY_CONFIG` when no merchant is stored, …), `message`, `checked`. Settlement news only — it never changes the payment's outcome.

### Retrying a payment safely

`merchantOrderId` is **your** reference for the sale — the order, basket or invoice in your POS —
and it is required on every SoftPOS rail that takes payment: the tap (`TapRequest`), the
merchant QR (`createPaymentContext`) and the customer-QR charge (`chargeCustomerQr`). The
SDK mints a new `merchantTransactionReference` for each attempt; the order ID is what ties the
attempts of one sale together, and it is what lets you retry without charging twice.

| Outcome of the attempt | Money moved? | Next payment for the order |
|---|---|---|
| `NOT_SENT` | No — it never reached Veyra | Allowed — fix the reason, use the **same** order ID |
| `RETRY` | No — Veyra did not send it to the bank | Allowed — the **same** order ID |
| `DECLINED` | No — the issuer or bank refused | Allowed — another token or method, the **same** order ID |
| `FAILED` | No | Allowed — fix the reason, the **same** order ID (not after `94`, below) |
| `PENDING` | Maybe | **Refused** — `94` / `FAILED` / `DUPLICATE_MERCHANT_ORDER_ID`, with `originalPayment`. Don't take another payment; wait for the SDK to resolve it |
| `ACCEPTED` | Yes — the customer was debited; the credit to the merchant's bank is queued | **Refused** the same way. Don't take another payment, and don't release goods until it is `APPROVED` |
| `APPROVED` | Yes — the order is paid | **Refused** the same way. Don't take another payment; a new sale gets a new order ID |

Keep the order ID for the life of the sale and drop it only when the order is paid or might be:

```kotlin
private var saleOrderId: String? = null     // your POS order id for the sale on screen

fun orderIdForAttempt(): String = saleOrderId ?: newOrderIdFromYourPos().also { saleOrderId = it }

fun attemptEnded(status: String) {
    // No money moved: the retry carries the SAME order id. APPROVED, ACCEPTED, PENDING or a status this
    // build doesn't know (treat it as pending): the order is paid or may be — never pay it again.
    if (status !in setOf(ResponseStatus.NOT_SENT, ResponseStatus.RETRY, ResponseStatus.DECLINED, ResponseStatus.FAILED)) {
        saleOrderId = null
    }
}

fun charge(amountMinor: Long) {
    softpos.tap.start(TapRequest(amountMinorUnits = amountMinor, merchantOrderId = orderIdForAttempt())) { event ->
        if (event is TapEvent.Result) {
            attemptEnded(event.result.responseStatus)
            onOutcome(event.result)        // "Try again" simply calls charge() again
        }
    }
}
```

The gateway enforces the rule, so reusing an order ID is always safe: the worst case is a `94`
whose `originalPayment` tells you the order is already paid (`APPROVED`), debited and waiting for
approval (`ACCEPTED`) or still being confirmed (`PENDING`). The full rule, with the order-status precedence behind it, is in
[The retry rule](#the-retry-rule) and [The merchant order ID](#the-merchant-order-id). The sample
does exactly this in `GetPaidActivity` (`orderIdForAttempt` / `attemptEnded`).

### Looking up a payment

"What happened to this order?" — one call, by **your** order ID, for every SoftPOS rail. You don't
say which rail took it.

```kotlin
// suspend — call from a coroutine. A read: never throws (except a setup mistake).
val lookup: VeyraLookup<OrderPaymentStatus> = softpos.paymentStatus(merchantOrderId)
val order = lookup.value                     // the order's status, or null when nothing is known
when (order?.responseStatus) {
    ResponseStatus.APPROVED -> showPaid(order)                 // never take another payment
    ResponseStatus.ACCEPTED -> showAccepted(order)             // debited; wait for APPROVED, never retry
    ResponseStatus.PENDING -> showStillConfirming(order)       // never retry; the SDK resolves it
    null -> showNothingKnown(lookup.failureReason)            // no record here, and the gateway could not be asked
    else -> offerPayment(sameOrderId = merchantOrderId)       // DECLINED / FAILED / RETRY: no money moved
}
lookup.failureReason?.let { showNote("Couldn't ask the gateway ($it)") }  // value = what this phone holds
```

**When to use it.** Whenever you hold an order ID but not a settled outcome: a payment that ended
`PENDING` or `ACCEPTED`, or your app restarting (or crashing, or losing the screen) before the result arrived. It
covers the token tap, the merchant QR (`createPaymentContext`) and the customer-QR charge — the
same order ID, whichever rail was used, so your POS never needs to remember the rail.

**The result — `OrderPaymentStatus`.** `responseStatus` is the **order's** status, decided by
precedence over all its attempts:

| Rank | Rule | `responseStatus` | What to do |
|---|---|---|---|
| 1 | any attempt `APPROVED` | `APPROVED` | Paid. Never take another payment for it |
| 2 | otherwise, any attempt `ACCEPTED` | `ACCEPTED` | The customer was debited and the credit is queued. **Never retry**, and wait for `APPROVED` before releasing goods; the SDK keeps checking |
| 3 | otherwise, any attempt `PENDING` | `PENDING` | It may have moved money. **Never retry**; the SDK keeps checking |
| 4 | otherwise, the **latest** attempt | `DECLINED`, `FAILED` or `RETRY` | No money moved. Pay again with the **same** order ID |
| 5 | no attempts | `RETRY`, `responseCode` `25`, reason `UNABLE_TO_LOCATE_RECORD` | Nothing was charged. Pay with the same order ID |

The other top-level fields — `responseStatusReason`, `responseCode`, `merchantTransactionReference`,
`transactionId`, `amountMinorUnits` — are the **deciding attempt**'s (the approved one, else the
accepted one, else the pending one, else the latest). `attempts` lists every attempt, newest first, each with its own
`merchantTransactionReference`, `transactionId`, `amountMinorUnits`, `responseCode`, `responseStatus` and
`responseStatusReason`. `answeredBy` says who answered: `"DEVICE"` or `"GATEWAY"`.

**Who answers.** When this phone's own record of the order is final (`APPROVED`, `DECLINED` or
`FAILED`) the SDK answers from it, with no network call. Otherwise — a local `PENDING`, only `RETRY`
attempts, or no record at all (another phone took it, or the app was reinstalled) — it asks the
gateway, because an attempt this phone never recorded can outrank its own.

**A payment still on its way counts.** A tap or customer-QR charge is on the history as `PENDING` before its request leaves, and the gateway's answer is combined with this phone's own attempts — so while a payment is in flight the lookup answers `PENDING` (don't take another payment), even when the gateway has no record of it yet.

**A merchant QR that has not been paid yet** answers `PENDING` on the phone that created it — the QR is
on its history from creation, as an open attempt — until the customer pays it. That is not a failure,
and it means the same thing: don't take another payment for the order while the QR can still be paid.
Asked from a phone with no record of the QR (another phone, or after a reinstall), the gateway has no
attempt to report, so it answers rank 4 — `RETRY` / `25` / `UNABLE_TO_LOCATE_RECORD`.

**It is a read.** It changes nothing, so asking again is always safe, and it never answers with an
outcome of its own. When the gateway could not be asked, `failureReason` says why
(`NO_NETWORK_CONNECTION`, `SDK_UNABLE_TO_CONNECT`, `NO_RESPONSE_RECEIVED`, `UPSTREAM_ERROR`, …) and
`value` is what this phone already holds for the order, if anything — so a `null` value with a
`failureReason` means "not known here", **not** "not paid". A blank order ID answers
`failureReason = INVALID_REQUEST`; a device with no registered merchant answers
`MISSING_MANDATORY_CONFIG` (with the local value, if any). `checked` is `failureReason == null`.
The wallet has no lookup by order ID — order IDs belong to the merchant side.

The sample has a **Look up an order** button on its Transactions page (`GetPaidActivity.lookUpOrder`).

### Observers

| Call | What it does | Returns |
|---|---|---|
| `observeTransactionResolved(listener: (TransactionResolvedEvent) -> Unit)` · `stopObservingTransactionResolved()` | Fires when a transaction left `PENDING` or `ACCEPTED` for a final status — and once before that, with `status` `ACCEPTED` (not final: keep waiting), when a payment becomes accepted. On any rail, including one started in an earlier session. `TransactionResolvedEvent`: `merchantTransactionReference`, `responseCode`, `status` (`APPROVED` / `DECLINED` / `FAILED`), `reason`. See [Holding a `PENDING` payment](#holding-a-pending-payment-and-being-told-when-it-settles). | `Unit`; the listener gets a `TransactionResolvedEvent` |
| `observeCreditConfirmation(listener: (CreditConfirmationEvent) -> Unit)` · `stopObservingCreditConfirmation()` | Fires when an approved sale's funds were confirmed in the merchant's bank (`status = "RECEIVED"`), or the SDK gave up after 30 days (`"UNABLE_TO_CONFIRM"` — never "not received"). `CreditConfirmationEvent`: `merchantTransactionReference` (match your sale), `creditTransactionId`, `status`, `amountMinorUnits`, `bankReference`, `creditedAt`. Only for sales whose bank supports confirmation, on every rail. | `Unit`; the listener gets a `CreditConfirmationEvent` |
| `observeMerchantStatusChanged(listener: (MerchantStatusEvent) -> Unit)` · `stopObservingMerchantStatusChanged()` | Fires when the stored merchant's backend status changed. `MerchantStatusEvent`: `merchantId`, `status`, `canAcceptPayments`, `previousStatus`. See [Merchant statuses](#merchant-statuses). | `Unit`; the listener gets a `MerchantStatusEvent` |

Three SDK-wide channels on the SoftPOS object. Each has **one listener — the last registration wins** — is delivered on the main thread, has **no replay** (read the store at start-up for anything that happened while your app was not listening), and is dropped on sign-out and on a customer switch (register again after `initialize`).

```kotlin
softpos.observeCreditConfirmation { confirmation ->
    if (confirmation.merchantTransactionReference == saleOnScreen) showCreditLine(confirmation.status) else toast(confirmation.status)
}
// when the screen that shows it goes away:
softpos.stopObservingCreditConfirmation()
```

### Migrating from 3.0.0 (SoftPOS)

3.0.1 puts every SoftPOS operation on the SoftPOS object, under the names iOS and React Native use.
The old names are **removed**, not deprecated — replace each call as below. Behaviour is unchanged
except where the table says otherwise. Result types and fields were renamed too: see
[Migrating from 3.0.0 — type and field names](#migrating-from-300--type-and-field-names).

| 3.0.0 | 3.0.1 |
|---|---|
| `VeyraSoftPosSdkConfig.builder(…).merchantId(…)` / `.merchantNameAndLocation(…)` / `.merchantCategoryCode(…)` / `.countryCode(…)` | Removed — the merchant's identity comes from registration only. The config is `(environment, paymentAppProviderId, enableNfc)` |
| `merchantService.registerPersonalMerchant(data, cb)` / `registerBusinessMerchant(data, cb)` with `MerchantRegistrationData` | `softpos.register(MerchantRegistration(merchantType = MerchantType.PERSONAL / BUSINESS, …), cb)` |
| `merchantService.getBanks(cb)` | `softpos.getBanks(cb)` |
| `merchantService.isRegistered()` | `softpos.isRegistered()` |
| `merchantService.getStoredMerchantData()` | `softpos.getStoredMerchantData()` |
| `VeyraSoftPOSSdk.storedMerchant(context, customerId)` | `VeyraSoftPOSSdk.getStoredMerchantData(context, customerId)` — the same init-free read, under the instance read's name |
| `merchantService.getStoredMerchantId()` / `hasStoredMerchant()` / `isMerchantActive()` | `softpos.getStoredMerchantId()` / `hasStoredMerchant()` / `isMerchantActive()` — `isMerchantActive()` is now `false` when no merchant is stored |
| `merchantService.refreshStatus()` (returned nothing) | `softpos.refreshStatus { response -> }` — answers the `MerchantStatusResult` |
| `merchantService.activate(cb)` / `deactivate(cb)` | `softpos.activate(cb)` / `deactivate(cb)` |
| `merchantService.updateMerchant(merchantName, emailAddress, …, cb)` (12 parameters) | `softpos.updateMerchant(MerchantUpdate(merchantName = …, …), cb)` |
| `cardPaymentService.makeCardPayment(request, callback, onCardDetected, onCardContactLost, onUnsupportedCard, onCardReadingComplete, onSendingRequestOnline, onReceivingOnlineResponse, onCreditConfirmation)` | `softpos.tap.start(request) { event -> }` — one `TapEvent` per step, ending with `TapEvent.Result` |
| `TransactionRequest.Builder(amount, currency, merchantOrderId, txType).build()` | `TapRequest(amountMinorUnits, currency = "566", merchantOrderId)` — a purchase; there is no transaction type. Checked by `tap.start` (a bad one ends `NOT_SENT` / `INVALID_REQUEST`), not when built |
| `TransactionRequest.amount` | `TapRequest.amountMinorUnits` |
| `TransactionRequest.performed3ds` / `Builder.performed3ds(…)` | Removed |
| `TransactionResponse` (the tap result) | `TapResult` — its fields are renamed too; see [Migrating from 3.0.0 — type and field names](#migrating-from-300--type-and-field-names) |
| `makeCardPayment(…, onCreditConfirmation = …)` | `softpos.observeCreditConfirmation { }` — registered once, SDK-wide |
| `cardPaymentService.isTransactionInProgress` / `isAwaitingCardTap` | `softpos.isTransactionInProgress()` / `isAwaitingCardTap()` |
| `cpmCustomerQrService.inspect(payload)` / `charge(scanned, merchantOrderId)` | `softpos.inspectCustomerQr(payload)` / `chargeCustomerQr(scanned, merchantOrderId)` |
| `ContextPaymentClient(context, environment).createContextPayment(merchantId, amountMinorUnits, currency, merchantOrderId, onExpired)` | `softpos.createPaymentContext(amountMinorUnits, currency = "566", merchantOrderId, onExpired)` — the stored merchant; no merchant stored is `NOT_SENT` / `MISSING_MANDATORY_CONFIG` |
| `ContextPaymentClient.contextStatus(txRef)` / `cancelQrExpiry()` | `softpos.contextStatus(txRef)` / `softpos.cancelQrExpiry()` |
| `transactionService.getLastTransactions(limit)` | `softpos.getTransactions(limit = 50)` |
| `transactionService.getTransaction(ref)` | `softpos.getTransaction(ref)` |
| `transactionService.generateTransactionReceipt(ref)` | `softpos.getReceipt(ref)` |
| `transactionService.paymentStatus(orderId)` / `refreshTransactionStatus(ref)` / `refreshCreditConfirmation(ref)` | `softpos.paymentStatus(orderId)` / `refreshTransactionStatus(ref)` / `refreshCreditConfirmation(ref)` |
| `TransactionStatusClient(context, environment).fetchStatus(merchantId, ref, date)` | `softpos.getTransactionStatus(ref, transactionDate)` — the stored merchant; returns `VeyraLookup<List<TransactionStatus>>` |
| — (new) | `softpos.getCreditConfirmation(creditTransactionId, amountMinorUnits)` |
| `TransactionResolvedObserver.onTransactionResolved { }` / `.clear()` | `softpos.observeTransactionResolved { }` / `softpos.stopObservingTransactionResolved()` |
| `CreditConfirmationObserver.onCreditConfirmation { }` / `.clear()` | `softpos.observeCreditConfirmation { }` / `softpos.stopObservingCreditConfirmation()` |
| `MerchantStatusObserver.onMerchantStatusChanged { }` / `.clear()` | `softpos.observeMerchantStatusChanged { }` / `softpos.stopObservingMerchantStatusChanged()` |

`VeyraSoftPOSSdk.isMerchantRegistered(context, customerId)`,
`signOut()` and `cancelPayment(merchantOrderId)` are unchanged.

---

## Wallet — making payments

Every operation is called on the wallet object (`val wallet = VeyraWalletSdk.initialize(...)`, or `VeyraSdk.wallet` in a combined app), under the same names as on iOS and React Native; callbacks arrive on the main thread; every call ends in an outcome you branch on by `responseStatus` and `responseStatusReason` — see [Errors and outcomes](#errors-and-outcomes).

### Add token

| Call | What it does | Returns |
|---|---|---|
| `getBanks(accountNumber?) { }` | The banks a token can be added from, or the one bank for an account number | `BankList` |
| `verifyAccount(params) { }` | Checks with the issuer that the account can be added | `VerifyAccountResponse` |
| `digitise(params) { }` | Adds the token and stores its payment data on the phone | `DigitiseResult` |
| `cancelDigitise(clientRequestId)` | Cancels a `digitise` while it is still on the phone | `CancelResult` |
| `deactivateDigitise(clientRequestId) { }` | Switches off, on the server, the token a `digitise` created when its answer never reached the phone | `TokenStatusUpdateResponse` |

Flow: `getBanks` → `verifyAccount` → `digitise`. On success the SDK receives, decrypts and stores the payment material on-device — the token can pay immediately (`APPROVED`) or after activation (`APPROVE_REQUIRE_AUTH`).

#### Screen lock and the token's payment keys

The token's payment keys on the phone are protected by the phone's secure hardware, which ties them
to the screen lock:

- **No screen lock, no token.** A phone with no PIN, pattern or password cannot hold payment keys,
  so adding a token fails there. Ask the customer to set a screen lock first.
- **Removing the screen lock deletes the protecting keys.** Android deletes them, and the SDK then
  discards the tokens' payment keys. Once a screen lock is set again, the SDK downloads new keys
  online — the token must go online before it can pay.
- **Existing installs migrate silently.** On the first launch after updating the SDK, tokens already
  on the phone are moved to the hardware-protected keys — no prompt and no network.

#### `getBanks`

Fetch the supported NUBAN banks, optionally filtered by account number. Call as soon as the user finishes entering their account number so the list is ready for the bank picker.

| Parameter | Required | Description |
|-----------|----------|-------------|
| `accountNumber` | No | 10-digit NUBAN. When supplied, returns only banks linked to that account; `null`/blank returns all supported banks (use as the "can't find my bank" fallback). |
| `callback` | **Mandatory** | `(BankList) -> Unit`. `responseStatus` `APPROVED` with `banks` (each `Bank` has `slug`, `name`, `institutionCode`), or `FAILED` with `responseStatusReason` (`INVALID_ACCOUNT_NUMBER`, `NO_NETWORK_CONNECTION`, …) and an empty list. A read, so never `PENDING`. |

```kotlin
wallet.getBanks(accountNumber = "1234567890") { list ->
    if (list.responseStatus != ResponseStatus.APPROVED) {
        showError(list.message ?: "Could not load banks (${list.responseStatusReason})")
        return@getBanks
    }
    when {
        list.banks.isEmpty() -> fetchAllBanks()          // fallback to the unfiltered list
        list.banks.size == 1 -> proceedWithBank(list.banks.first())
        else                 -> showBankPicker(list.banks)
    }
}
```

#### `verifyAccount`

Check whether an account can be tokenised before digitising. Eligible when `responseStatus == "APPROVED"`; the callback always receives a `VerifyAccountResponse`, and the check is a read, so it is never `PENDING`.

**`VerifyAccountParams.Builder`:**

| Parameter | Required | Description |
|-----------|----------|-------------|
| `accountNumber` | **Mandatory** | The customer's bank account number (10-digit NUBAN). |
| `institutionCode` | **Mandatory** | From `Bank.institutionCode`. |
| `walletAccountId` | **Mandatory** | The customer's registered email address or phone number — a value the issuer already holds for this account, not an internal id of your own. The SDK derives a hash from it; it is not sent raw. The issuer checks the hash against its own records, so an identifier it has never seen (a GUID, a placeholder) fails eligibility. |
| `.accountHolderName(String)` | Optional | Full name of the account holder. |
| `.accountNumberSource(AccountNumberSource)` | Optional | How the number was captured: `MANUAL`, `SCAN`, `CARD_ON_FILE`, `RECENT`, `APPLICATION`, `EXISTING_TOKEN`, `OTHER`. Default `MANUAL`. |

```kotlin
val params = VerifyAccountParams.Builder(
    accountNumber = "1234567890",
    institutionCode = "000000",
    walletAccountId = "ada@example.com"
)
    .accountHolderName("Ada Obi")
    .accountNumberSource(AccountNumberSource.MANUAL)
    .build()

wallet.verifyAccount(params) { response ->
    when (response.responseStatus) {
        ResponseStatus.APPROVED -> proceedToDigitise()
        // The check ran and the answer is no: responseStatusReason is the issuer's cause.
        ResponseStatus.DECLINED -> showError(response.message ?: "This account is not eligible")
        // FAILED (could not be run, or never sent, e.g. NO_NETWORK_CONNECTION): retry is safe.
        else -> showError("Eligibility check failed: ${response.responseStatusReason}")
    }
}
```

`VerifyAccountResponse`: `responseStatus`, `responseStatusReason` (the issuer's cause on a decline), `responseCode` (the issuer's decision literal), `message`, and `isApproved` (`responseStatus == APPROVED`). The SDK counts the tokens already in this wallet itself.

#### `digitise`

Add the token: the SDK attests the device, sends the request, and on success decrypts and stores the token material on-device. The **tokenisation recommendation is your app's business decision** — the SDK never assumes one.

**`DigitiseParams`** — the same fields, names and required set as on iOS and React Native:

| Parameter | Required | Description |
|-----------|----------|-------------|
| `accountNumber` / `institutionCode` | **Mandatory** | The account being added. |
| `accountHolderName` | **Mandatory** | Full name. |
| `walletAccountId` | **Mandatory** | Same identifier as in `verifyAccount` — the account's registered email or phone. |
| `emailAddress` | **Mandatory** | The customer's email. |
| `recommendation` | **Mandatory** | `TokenizationRecommendation.APPROVE` / `DECLINE` / `REQUIRE_ADDITIONAL_AUTHENTICATION` — **your** risk decision for this request. |
| `consumerIdentifier` | Optional | Your stable identifier for this consumer. |
| `bvn` | Conditional | The customer's BVN. Optional when your payment app provider is registered as the account issuer; otherwise the backend refuses with `BVN_REQUIRED`. Blank is sent as absent. |
| `accountHolderAddress` | Optional | Postal address. |
| `mobileNumber` | Optional | The customer's mobile number. |
| `clientRequestId` | Optional | Your own ID for this attempt; set one to be able to cancel it with `cancelDigitise` — see [Cancelling a call](#cancelling-a-call). Default: SDK-generated, not cancellable. |
| `accountNumberSource` | Optional | Default `MANUAL`. |
| `deviceScore` / `accountScore` | Optional | `TrustScore`: `UNTRUSTED`, `LOW_TRUST`, `MODERATE_TRUST`, `TRUSTED`, `HIGHLY_TRUSTED`. Default `LOW_TRUST`. |
| `recommendationReasons` | Optional | `List<TokenizationRecommendationReason>`. Default `[UNABLE_TO_ASSESS]`. |
| `bankName` | Optional | The bank's display name, kept on the stored token (`Token.bankName`). Not sent. |

A required field left blank is an outcome, not a throw: the callback gets `NOT_SENT` / `INVALID_REQUEST` and nothing is sent. `digitise` throws only for missing configuration.

```kotlin
val params = DigitiseParams(
    accountNumber = accountNumber,
    institutionCode = institutionCode,
    accountHolderName = "Ada Obi",
    walletAccountId = "ada@example.com",
    emailAddress = "ada@example.com",
    recommendation = TokenizationRecommendation.APPROVE,
    consumerIdentifier = customerId,             // optional: your stable id for this customer
    bvn = bvn,                                   // optional only if your provider is the account issuer
    accountHolderAddress = address,
    mobileNumber = mobileNumber,
    accountNumberSource = AccountNumberSource.MANUAL,
    deviceScore = TrustScore.TRUSTED,
    accountScore = TrustScore.HIGHLY_TRUSTED,
    recommendationReasons = listOf(TokenizationRecommendationReason.GOOD_ACTIVITY_HISTORY),
)

wallet.digitise(params) { result ->
    when (result.responseStatus) {
        ResponseStatus.APPROVED ->
            // The card is provisioned. The add-card decision says whether it needs activation.
            if (result.requiresActivation)                  // responseCode == APPROVE_REQUIRE_AUTH
                showActivationMethods(result.tokenUniqueReference, result.activationMethods)
            else showCardAdded()                            // can pay now
        ResponseStatus.DECLINED -> showError(result.message ?: "The bank declined this account")
        // FAILED (start a new add card — never PENDING) or NOT_SENT (fix the reason, retry):
        else -> showError(result.message ?: result.responseStatusReason ?: "Could not add card")
    }
}
```

`DigitiseResult`: `responseStatus` and `responseStatusReason` (the outcome — branch on these first; see [Table C](#table-c--veyra-token-service-wallet-add-token-activation-tokens)), `responseCode` (the add-token decision: `APPROVED` / `APPROVE_REQUIRE_AUTH` / `DECLINED`), `tokenUniqueReference` (the token's identity for every later call), `activationMethods` (`ActivationMethodInfo(medium, contact)`; empty unless activation is needed), `tokenStored` (the token's payment data is on the phone), `clientRequestId` (the id this attempt was sent with — yours, or the one the SDK generated; see [`deactivateDigitise`](#deactivatedigitise)), `message`, plus `isApproved` (`responseStatus == APPROVED`) and `requiresActivation` (`responseCode == APPROVE_REQUIRE_AUTH`). The same type as on iOS and React Native.

#### `cancelDigitise`

`wallet.cancelDigitise(clientRequestId)` cancels the `digitise` started with that `clientRequestId`
while its request is still on the phone, and answers at once with a `CancelResult`. See
[Cancelling a call](#cancelling-a-call).

#### `deactivateDigitise`

A `digitise` that was sent but got no usable answer ends `FAILED` with `NO_RESPONSE_RECEIVED` or
`UPSTREAM_ERROR`. The Veyra token service may still have created the token, and its details never
reached the phone, so it can never pay. Switch it off with the attempt's `clientRequestId`
(`DigitiseResult.clientRequestId`), then let the customer add the token again — a new `digitise` with a
new id. Only the phone that sent the `digitise` can do this.

```kotlin
wallet.digitise(params) { result ->
    val lost = result.responseStatus == ResponseStatus.FAILED &&
        result.responseStatusReason in setOf(OutcomeReason.NO_RESPONSE_RECEIVED, OutcomeReason.UPSTREAM_ERROR)
    if (lost) {
        wallet.deactivateDigitise(result.clientRequestId!!) { cleanup ->
            // APPROVED: switched off. FAILED / NO_TOKEN_CREATED or DIGITISATION_NOT_FOUND: nothing to
            // switch off. PENDING: no answer — call again.
            showError("Card not added — please try again")
        }
    }
}
```

| `responseStatus` / `responseStatusReason` | Meaning | What to do |
|---|---|---|
| `APPROVED` | The token was switched off (or already was). `tokenUniqueReference` names it; if it is on this phone it is removed with its data. | Let the customer add the token again. |
| `FAILED` / `NO_TOKEN_CREATED` | The add-token ended before a token was created. | Nothing to switch off. |
| `FAILED` / `DIGITISATION_NOT_FOUND` | No finished add-token with that id from this phone. One still running on the server is not found until it ends. | If the add-token had only just failed, call again after a minute. |
| `FAILED` / `TOKEN_STATE_CONFLICT` | The token's status does not allow switching it off. | Contact support. |
| `PENDING` | Sent, no usable answer. | Call again — a repeat is harmless. |
| `FAILED` / `INVALID_REQUEST` | `clientRequestId` was blank; nothing was sent. | Pass the id from `DigitiseResult`. |

Every `clientRequestId` is used once: a `digitise` that reuses one this app has already sent is refused
with `FAILED` / `DUPLICATE_CLIENT_REQUEST_ID`. Leave `clientRequestId` unset and the SDK generates a new
one each time.

---

### Activation

| Call | What it does | Returns |
|---|---|---|
| `requestActivationCode(tokenUniqueReference, medium, reason = ADD_CARD) { }` | Sends an activation code to the method the customer picked | `ActivationCodeResponse` |
| `activate(tokenUniqueReference, activationCode) { }` | Activates the token with the code the customer entered | `ActivateResponse` |
| `observeActivation(tokenUniqueReference, onActivated, onTimeout, onError?)` | Polls a token activated out of band (call centre, website, issuer app) | — (callbacks) |
| `pauseActivationObserver(ref)` / `resumeActivationObserver(ref)` / `stopActivationObserver(ref)` | Pause, resume or stop that polling | — |
| `hasActivationObserver(ref)` | Whether an observer for that token is still polling | `Boolean` |

When digitise returns `APPROVE_REQUIRE_AUTH`, the response carries the issuer's **activation methods**. Branch on each entry's `medium`:

| Medium | UI | Then |
|---|---|---|
| `MASKED_EMAIL` / `MASKED_MOBILE_PHONE` | Show the masked contact, let the user pick | `requestActivationCode` → OTP entry → `activate` |
| `CALL_CENTER_PHONE` / `AUTOMATED_CALL_CENTER_PHONE` | Show the phone number + "Call now" | `observeActivation` while they call |
| `WEBSITE` | Show the domain + "Open website" | `observeActivation` |
| `MOBILE_APPLICATION` | "Open your bank's app" | `observeActivation` |

#### `requestActivationCode`

OTP delivery for the `MASKED_EMAIL` / `MASKED_MOBILE_PHONE` methods.

| Parameter | Required | Description |
|-----------|----------|-------------|
| `tokenUniqueReference` | **Mandatory** | The token being activated. |
| `medium` | **Mandatory** | `ActivationMedium.MASKED_EMAIL` or `ActivationMedium.MASKED_MOBILE_PHONE` — the method the customer picked. The code goes to that method's contact. |
| `reason` | Optional | `ActivationReason.ADD_CARD` (default), `VERIFY_ACCOUNT` or `OTHER`. |
| `callback` | **Mandatory** | `(ActivationCodeResponse) -> Unit` — always an outcome. |

```kotlin
wallet.requestActivationCode(
    tokenUniqueReference = ref,
    medium = ActivationMedium.MASKED_MOBILE_PHONE,  // the method the customer picked
) { response ->
    when (response.responseStatus) {
        ResponseStatus.APPROVED -> response.expirationDateTime?.let { startCountdown(it) }
        ResponseStatus.FAILED -> when (response.failureCode) {        // reason = the failure code
            ActivationFailureCode.CODE_REQUEST_RATE_LIMITED -> disableResendForNow()
            ActivationFailureCode.ACTIVATION_LOCKED -> showLockedTerminal()
            else -> showError(response.message)
        }
        else -> showError(response.message)     // PENDING: nothing to enter yet
    }
}
```

`ActivationCodeResponse`: `responseStatus` + `responseStatusReason` (on `FAILED` the reason is the failure code), `tokenUniqueReference`, `expirationDateTime` (ISO-8601 — drive your countdown from it), `status` (`SUCCESS` / `FAILURE`), `message`, `failureCode` (typed `ActivationFailureCode`, null on success) + `failureCodeRaw`. Branch on `responseStatus`, then on `failureCode`, never on `message`: `CODE_REQUEST_RATE_LIMITED` means disable "resend" until later but keep the flow open; `ACTIVATION_LOCKED` is terminal — end the flow and point the user at their issuer. Codes are limited-attempt and rate-limited — see [Activation — `responseStatus` + `failureCode`](#activation--responsestatus--failurecode).

#### `activate`

Submit the code the customer received. Activated when `responseStatus == "APPROVED"`; the callback always receives an `ActivateResponse`.

```kotlin
wallet.activate(tokenUniqueReference = ref, activationCode = code) { response ->
    when {
        response.responseStatus == ResponseStatus.APPROVED -> navigateToWallet()
        // FAILED / NO_NETWORK_CONNECTION (or SDK_UNABLE_TO_CONNECT): the code never reached the
        // issuer — the same code can be entered again once connected.
        response.responseStatusReason == OutcomeReason.NO_NETWORK_CONNECTION ||
            response.responseStatusReason == OutcomeReason.SDK_UNABLE_TO_CONNECT ->
            showError(response.message ?: "Connect and try again")
        response.failureCode == ActivationFailureCode.CODE_INVALID ->
            showError("Wrong code — ${response.attemptsRemaining} attempts left")
        response.failureCode == ActivationFailureCode.MAX_ATTEMPTS_EXCEEDED -> {
            // The cycle is closed. On RecommendDelete.MUST delete the token and restart
            // the add-card flow; on MAY, deletion is advisory.
            endActivationCycle(response.recommendDelete)
        }
        response.failureCode == ActivationFailureCode.ACTIVATION_LOCKED -> showLockedTerminal()
        response.failureCode == ActivationFailureCode.CODE_EXPIRED -> offerResend()
        else -> showError(response.message ?: "Wrong code — try again")
    }
}
```

`ActivateResponse` carries `responseStatus` / `responseStatusReason` (on `FAILED` the reason is the failure code), `tokenUniqueReference`, `status`, `message`, and these failure fields (all null on success): `failureCode` — typed `ActivationFailureCode`, one of `TOKEN_NOT_FOUND`, `TOKEN_NOT_ACTIVATABLE`, `ACTIVATION_LOCKED`, `NO_PENDING_ACTIVATION`, `CODE_EXPIRED`, `CODE_INVALID`, `MAX_ATTEMPTS_EXCEEDED`, `CODE_REQUEST_RATE_LIMITED`, `INVALID_REQUEST`, `ACTIVATION_FAILED`, or `UNKNOWN` for a code newer than this SDK (raw value in `failureCodeRaw`); `attemptsRemaining` — code attempts left where a cap applies (0 when exhausted/locked); `recommendDelete` — `RecommendDelete.MUST` / `MAY` after an exhausted cycle (delete the dead token rather than leaving it in the token list), null otherwise (raw in `recommendDeleteRaw`).

#### `observeActivation` (+ pause / resume / stop / `hasActivationObserver`)

For the out-of-band methods (call centre / website / issuer app) the activation happens elsewhere — observe the token until it activates. The SDK polls every 10 s for up to 5 minutes; callbacks arrive on the main thread; observing the same token again replaces the previous observer.

| Parameter | Description |
|-----------|-------------|
| `tokenUniqueReference` | The token being activated. |
| `onActivated` | Fires exactly once when the token becomes active — navigate to the wallet. |
| `onTimeout` | After 5 minutes without activation — show a fallback message (the SDK keeps checking in the background thereafter). |
| `onError` | Optional — each failed check (polling continues). |

Wire the lifecycle: `pauseActivationObserver(ref)` when the screen backgrounds, `resumeActivationObserver(ref)` on return (the timeout clock keeps running while paused — if it lapsed, `onTimeout` fires immediately), `stopActivationObserver(ref)` when the screen is dismissed. For a one-shot check, see [`tokenStatus`](#tokenstatus). `hasActivationObserver(ref)` says whether an observer for that token is still polling.

```kotlin
wallet.observeActivation(
    tokenUniqueReference = ref,
    onActivated = { refreshCards() },
    onTimeout = { showHint("Still pending — we'll keep checking") }
)
// onPause → pauseActivationObserver(ref); onResume → resumeActivationObserver(ref)
// onDestroy → stopActivationObserver(ref)
```

---

### Tokens

| Call | What it does | Returns |
|---|---|---|
| `getTokens()` | The tokens in this wallet that can pay. Local read | `List<Token>` |
| `getActiveToken()` | The token a tap or a payment QR pays with | `Token?` |
| `setActiveToken(tokenUniqueReference)` | Selects the token payments use; arms tap-to-pay when a pay session is open | `TokenSelection` |
| `getToken(tokenUniqueReference)` | One token | `Token?` |
| `tokenStatus(tokenUniqueReference) { }` | Asks the server for the token's status | `TokenStatusResult` |
| `deactivateToken(tokenUniqueReference) { }` | Deactivates the token on the server and removes it from the phone | `TokenStatusUpdateResponse` |
| `getPaymentApplicationInstanceId()` | This install's SDK-generated instance ID | `String` |

#### `getTokens`

The wallet's tokens, from the SDK's local registry — no network call.

```kotlin
// Synchronous local read — run off the main thread for large wallets:
val tokens = withContext(Dispatchers.IO) { wallet.getTokens() }
val selected = tokens.firstOrNull { it.isSelected }
// Grey out and disable pay actions while the selected card requires online refresh:
payButtons.isEnabled = selected?.requiresOnline != true
```

`Token`: `tokenUniqueReference` (the identifier every wallet call takes; always set), `maskedPan` (`**** **** **** 1234` — never more than the last four), `panLastFour`, `cardHolderName` (the token's display name — scheme label + masked last four, e.g. `AFRIGO ****1234`; not a person's name, and the same value the token presents in EMV tag `5F20`), `expiry` (`MM/YY`), `cardScheme`, `status` (the lifecycle `TokenStatus`; `null` when never status-synced), `isActive` (activated and can pay), `isSelected` (the token payments use — at most one), `requiresActivation` (added, but must be activated before it can pay), `activationMethods` (how to activate, while `requiresActivation`), `requiresOnline` (see below), `deviceNotBound` (see below), `bankName` (from `DigitiseParams.bankName`). `getToken(tokenUniqueReference)` reads one token (or `null`). Only tokens that can pay are listed: a token whose payment data is gone from the phone is dropped from the list.

**`requiresOnline`** — `true` when the token cannot pay until the wallet has been **online** to refresh it. Render the token greyed-out and non-tappable and prompt the user to connect; the flag derives fresh on every read and clears on its own once the SDK's automatic refresh succeeds. There is no manual "refresh keys" call — key management is entirely SDK-owned.

**`deviceNotBound`** — `true` when the backend refused to issue payment keys for this token to this device: the token was added on another phone, or on this one before the app was reinstalled or its data wiped. The SDK stops asking for keys for that token. Render it greyed-out and non-tappable with "Add this token again on this phone" — **not** "go online": while it is `true`, `requiresOnline` is always `false`, because connecting cannot fix it. Removing the token and adding it again on this phone is the only remedy, and removal is the only thing that clears the flag.

**`cardDataMissing`** — `true` when the token's payment data is no longer on this phone. The token stays in `getTokens()` so you can show it, but it cannot pay and cannot be selected. Render it greyed-out and non-tappable with "Remove this token and add it again".

#### Handling token states in your UI

A token is not simply "there or not" — it can be awaiting activation, frozen for a refresh, or suspended server-side. Derive one display state per token, in this precedence order, every time you render the wallet:

| Precedence | State | How you observe it | UI treatment | What unblocks it |
|---|---|---|---|---|
| 1 | **Needs activation** | `token.requiresActivation` | Show the token with an **"Activate"** badge/button that launches the [activation flow](#activation). Pay actions hidden. | `activate` succeeding, or `observeActivation` firing `onActivated`. |
| 2 | **Requires online** | `requiresOnline == true` | **Grey the token out and make it non-tappable**; overlay a "Connect to the internet" hint; disable every pay affordance (tap surface, scan-to-pay, show-QR buttons). | Nothing you call — the SDK refreshes the token itself the next time the device is online. Re-read the list and the flag has cleared. |
| 2 | **Not bound to this device** | `deviceNotBound == true` (`requiresOnline` is then always `false`) | Grey the token out and make it non-tappable; overlay "Add this token again on this phone" — **not** a connect hint; disable every pay affordance. | Only removing the token and adding it again on this phone. Going online does not help. |
| 2 | **Payment data missing** | `cardDataMissing == true` (`isActive` and `requiresOnline` are then `false`) | Grey the token out and make it non-tappable; overlay "Remove this token and add it again"; disable every pay affordance. `setActiveToken` answers `CARD_DATA_MISSING` for it. | Only removing the token (`deactivateToken`) and adding it again. |
| 3 | **Inactive server-side** (suspended, expired) | `token.isActive == false`, with `token.status` saying **why** (`SUSPENDED` / `PENDING_ACTIVATION` / `EXPIRED` — a pay attempt ends `NOT_SENT` / `TOKEN_NOT_ACTIVE`) | Grey the token out; word the indicator from `status` — "Suspended — contact your bank" vs "Expired — re-add the token". Disable pay affordances; don't offer retry — the state is issuer-controlled. | A later automatic status sync seeing the token active again. |
| 4 | **Payable** | None of the above | Normal rendering; pay affordances enabled for the selected token (`isSelected`). | — |

Two rules make this robust:

- **Derive, don't cache.** Every state above is computed fresh on each read and clears itself — re-read the token list whenever your wallet screen (re)appears and after any payment attempt, rather than storing state.
- **Gate the affordances, not just the token face.** Disabling only the token image but leaving a "Scan to pay" button live produces the refusals at pay time; disable the actions too, and treat the `NOT_SENT` outcomes (reason `ONLINE_REQUIRED` / `TOKEN_NOT_ACTIVE` / `DEVICE_NOT_BOUND`) as the backstop, not the primary UX.

The sample's token list + pay-screen gating:

```kotlin
val tokens = withContext(Dispatchers.IO) { wallet.getTokens() }

// Per-card rendering:
fun bind(card: Token) {
    when {
        card.requiresActivation -> {          // 1. needs activation
            cardView.alpha = 1f
            activateBadge.isVisible = true
            activateBadge.setOnClickListener { launchActivationFlow(card) }
        }
        card.requiresOnline -> {              // 2. frozen until online
            cardView.alpha = 0.4f             // greyed out
            cardView.isClickable = false      // non-tappable
            stateHint.text = "Connect to the internet to use this card"
        }
        card.deviceNotBound -> {              // 2. keys refused to this device
            cardView.alpha = 0.4f
            cardView.isClickable = false
            stateHint.text = "Add this card again on this phone"   // not "go online"
        }
        !card.isActive -> {                   // 3. suspended/inactive server-side
            cardView.alpha = 0.4f
            cardView.isClickable = false
            stateHint.text = when (card.status) {   // say why, not just that
                TokenStatus.SUSPENDED -> "Card suspended — contact your bank"
                TokenStatus.EXPIRED -> "Card expired — re-add it"
                TokenStatus.PENDING_ACTIVATION -> "Activate this card to use it"
                else -> "Card unavailable — contact your bank"
            }
        }
        else -> renderNormally(card)          // 4. payable
    }
}

// Screen-level gating — disable the pay actions with the selected card, not just its face:
val selected = tokens.firstOrNull { it.isSelected }
val blocked = selected == null || selected.requiresOnline || selected.deviceNotBound
scanToPayButton.isEnabled = !blocked
showQrButton.isEnabled = !blocked
```

A deactivated token needs no rendering rule — the SDK removes it from the list entirely when your app calls `deactivateToken`.

#### `getActiveToken`

Read the currently selected token, or `null` when none is selected — the counterpart to
`setActiveToken`, and the way a screen answers "which token would pay right now?" without inferring
it from a list.

```kotlin
val active: Token? = wallet.getActiveToken()
```

Synchronous, and a read of stored state rather than a network call. It returns `null` both when no
token has ever been selected and when the selected token has since been removed, so treat `null` as
"prompt the customer to choose" rather than as an error.

The selection is stored on the phone for the signed-in customer. It survives repeated `initialize`
calls, a new activity and an app restart, and a read straight after `setActiveToken` sees it: no
delay is needed. The first token added to an empty wallet is selected for you, and a token is fully
stored before `digitise` delivers its result (`DigitiseResult.tokenStored` says so).

With nobody signed in (after `signOut()`, or before `initialize` in a fresh process) this call
throws `VeyraError` with `code = NOT_SIGNED_IN`; it does not return `null`. Do not show that error
as "no token": call `initialize` with the customer and read again. See
[Customers](#customers-signing-in-signing-out-switching).

#### `setActiveToken`

Select the token payments use (at most one; `Token.isSelected` marks it), by its `tokenUniqueReference`. Selecting it also arms it for tap-to-pay (unless your app has [closed its pay session](#arming-and-disarming-tap-to-pay-pay-session)). The selection happens on the phone — nothing is sent — and it returns a `TokenSelection` instead of throwing (only a [setup error](#1-setup-errors-thrown) throws). Tap events and refusals are observed separately, once, not per selection:

```kotlin
// Once, after initialize — for whichever card is active. Main thread.
wallet.observeTapEvents { event ->
    when (event) {
        is WalletTapEvent.TransactionStarted -> showHoldStill()
        // response.status: "APPROVED" / "DECLINED" / "ERROR"; response.amountMinorUnits;
        // response.tokenUniqueReference; response.reference for the history row
        is WalletTapEvent.TransactionCompleted -> showTapResult(event.response)
    }
}

// Payments refused before anything was sent — see "Refused payments" below.
wallet.observePaymentRefusals(
    tokenUniqueReference = token.tokenUniqueReference,
    onRequireOnline = { refusal -> showError("Connect to the internet to pay ${refusal.amountMinorUnits}") },
    onAmountExceedCardLimit = { showError("That amount is too large for this card — try another card") },
    onDeviceNotBound = { showError("Add this card again on this phone to pay with it") },
)

val selection: TokenSelection = wallet.setActiveToken(token.tokenUniqueReference)
if (!selection.selected) {
    // FAILED / CARD_NOT_FOUND (not in this wallet) or CARD_DATA_MISSING (remove and add it again)
    showError(selection.message ?: "Could not select this card")
}
```

| `TokenSelection.responseStatus` | `responseStatusReason` | Meaning |
|---|---|---|
| `APPROVED` | — | The token is now the one payments use (`selected == true`) |
| `FAILED` | `CARD_NOT_FOUND` | No token with that `tokenUniqueReference` is in this wallet. Nothing changed |
| `FAILED` | `CARD_DATA_MISSING` | The token is listed but its payment data is not on this phone — remove it and add it again |

`stopObservingTapEvents()` and `stopObservingPaymentRefusals(tokenUniqueReference)` stop them — call them when the screen that registered them goes away. A token whose payment data is gone answers `CARD_DATA_MISSING` here, and is not in `getTokens()`.

#### `getToken`

`wallet.getToken(tokenUniqueReference)` reads one token from the phone, or `null` when it is not in
this wallet (or cannot pay — see [`getTokens`](#gettokens)).

#### `tokenStatus`

`wallet.tokenStatus(tokenUniqueReference) { result: TokenStatusResult -> }` asks the server for the
token's status once and updates the stored token. `responseStatus` `APPROVED` comes with
`lifecycleStatus` (`TokenStatus`: `ACTIVE` / `PENDING_ACTIVATION` / `SUSPENDED` / `DEACTIVATED` /
`EXPIRED`, or `UNKNOWN` for a value newer than this SDK; the raw value is in `tokenStatus`). It lets
you say "suspended — contact your bank" vs "pending — enter your code" vs "expired — add it again".
Otherwise `FAILED` with `responseStatusReason` and `lifecycleStatus == null` (a read, never `PENDING`).

#### `deactivateToken`

`deactivateToken(ref) { response: TokenStatusUpdateResponse -> }` deactivates on the backend, then wipes every on-device artefact for the token and promotes the next token to active. The callback always receives an outcome: `APPROVED` (removed); `FAILED` (`TOKEN_NOT_FOUND`, `TOKEN_STATE_CONFLICT`); `PENDING` (sent, no usable answer — re-read the token list before trying again). Never sent (e.g. offline) is also `FAILED`, with the reason (`NO_NETWORK_CONNECTION`) — retry once it is fixed.

```kotlin
wallet.deactivateToken(ref) { response ->
    when (response.responseStatus) {
        ResponseStatus.APPROVED -> refreshCards()
        ResponseStatus.PENDING -> { showHint("Still removing — check again shortly"); refreshCards() }
        else -> showError("Failed to remove card: ${response.message ?: response.responseStatusReason}")
    }
}
```

#### `getPaymentApplicationInstanceId`

`wallet.getPaymentApplicationInstanceId()` returns this install's `payment_application_instance_id` —
SDK-generated (`VYRA` + 32 hex characters), minted on first use, never backed up, new on reinstall.
Read-only: the app cannot set or regenerate it.

---

### Tap to pay

| Call | What it does | Returns |
|---|---|---|
| `openPaySession(activity)` | Arms tap-to-pay on your pay screen until `closePaySession` | `PaySessionResult` |
| `closePaySession()` | Disarms tap-to-pay at once | — |
| `isPaySessionOpen()` | Whether a session opened with `openPaySession` is open | `Boolean` |
| `observeTapEvents { }` / `stopObservingTapEvents()` | Tap started / completed at a terminal, for whichever token is active | `WalletTapEvent` (to the listener) |

#### Arming and disarming tap-to-pay (pay session)

Tap-to-pay is armed only while your pay screen is in front. If your pay screen is **its own
Activity** and you initialise the SDK from it (`activity = this`), the SDK follows that Activity
on its own: it arms on resume and disarms on pause. You need nothing else.

Use a **pay session** when that is not enough:

- **Your app has one Activity** (Jetpack Compose navigation, fragments). Navigating between
  destinations does not pause the Activity, so the SDK cannot tell that the user left the pay screen.
- **You disarm while the pay screen stays up**: a Cancel button, or your own "hold near the
  reader" countdown that expires.

```kotlin
// The pay screen is showing (onResume, or your navigation destination becoming visible):
val session = VeyraWalletSdk.getInstance()!!.openPaySession(activity)
if (!session.opened) {
    when (session.responseStatusReason) {
        PaySessionResult.NFC_DISABLED -> askToTurnOnNfc()
        PaySessionResult.NFC_UNAVAILABLE -> offerQrOnly()
        else -> showError(session.message ?: "Tap-to-pay is not available right now")
    }
}

// Cancel pressed, your countdown expired, or the user navigated away from the pay screen:
VeyraWalletSdk.getInstance()?.closePaySession()

// "Try again" on the same screen re-arms it:
VeyraWalletSdk.getInstance()!!.openPaySession(activity)
```

What each call does:

- **`openPaySession(activity)`** claims tap-to-pay for that screen. While the session is open, the
  SDK disarms when the screen goes to the background, re-arms when it comes back, and closes the
  session if the activity is destroyed. It also **keeps the screen awake**, because a phone whose
  screen has gone off cannot pay by tap. `closePaySession` lets the screen sleep again. If your
  activity already keeps its screen on, the SDK leaves that setting alone. If you call it before the activity has resumed, it arms on
  the resume. Calling it again on the same screen re-opens a closed session. Main thread only.
- **`closePaySession()`** disarms at once. From the moment it returns, a terminal that taps the phone
  gets "application not found". That holds **even if your app is the phone's default payment app**.
  A tap that a terminal has already started is allowed to finish. The selected token stays selected.
  You can call it from any thread, more than once, and with no session open.
- **A closed session stays closed** when the same screen goes to the background and comes back. Only
  `openPaySession` re-opens it, or another wallet screen that the SDK follows coming to the front.
  Selecting a token with `setActiveToken` while the session is closed does not re-arm it.

Nothing is sent. `openPaySession` returns a `PaySessionResult` instead of throwing:

| `responseStatus` | `responseStatusReason` | Meaning | What to do |
|---|---|---|---|
| `APPROVED` | — | The session is open (`opened == true`) | Show "Hold near the reader" |
| `FAILED` | `NFC_DISABLED` | NFC is switched off | Ask the user to turn NFC on, then call `openPaySession` again |
| `FAILED` | `NFC_UNAVAILABLE` | The device has no NFC (or is an emulator) | Offer the QR rails instead |
| `FAILED` | `MODE_REFUSED` | Combined apps: a SoftPOS payment is in progress | Let it finish, then call `openPaySession` again |
| `FAILED` | `TAP_ROUTING_REFUSED` | The phone would not route taps to your screen, and your app is not the default payment app | Ask the user to make your app the default payment app |
| `FAILED` | `SCREEN_NOT_ACTIVE` | The activity is finishing or destroyed | Call it from the live pay screen |

On `FAILED`, nothing changed: a closed session stays closed.

The same three calls exist with the same names on iOS (`VeyraWallet.shared`) and React Native
(`wallet.openPaySession()` / `wallet.closePaySession()` / `wallet.isPaySessionOpen()`). iPhone cannot
pay by tap, so there `openPaySession` always answers `FAILED` / `NFC_UNAVAILABLE`, and shared code
handles it the same way as an Android phone without NFC.
`openPaySession` throws `VeyraError` (`INVALID_CONFIGURATION`) only for integration
mistakes: `enableNfc = false` in `VeyraWalletSdkConfig`, or a call that is not on the main thread.

#### `observeTapEvents`

`wallet.observeTapEvents { event -> }` registers one listener for the wallet, whichever token is
active; registering again replaces it, and `stopObservingTapEvents()` removes it. Events arrive on the
main thread: `WalletTapEvent.TransactionStarted(tokenUniqueReference)` when a terminal starts reading
the token, and `WalletTapEvent.TransactionCompleted(response)` with what the phone saw. That is a
token-reading event, not the payment's outcome — see [Wallet tap](#wallet-tap--transactioncompleted).
Register it again after each `initialize`. The example is under [`setActiveToken`](#setactivetoken).

---

### QR pay

| Call | What it does | Returns |
|---|---|---|
| `showQrToPay(amountMinorUnits, onExpired?) { }` | Renders a payment QR for the active token; `onExpired` fires when it lapses | `Result<PaymentQr>` |
| `cancelQrExpiry()` | Stops the `onExpired` watch | — |
| `inspectScannedQr(payload)` | Verifies a scanned merchant QR on the phone | `ScanInspection` |
| `payScannedContext(verified) { }` | Pays a verified merchant QR with the active token | `Result<PaymentOutcome>` |
| `cancelPayment(merchantOrderId)` | Cancels a `payScannedContext` while it is still on the phone | `CancelResult` |

#### Show QR to pay (customer-presented)

The customer keys nothing at the till: your app asks the amount first (the merchant states it), authenticates, and renders a **dynamic payment QR** with the amount cryptographically bound inside. Fully offline — the merchant's SoftPOS submits the payment; the outcome lands in history via reconciliation.

#### `showQrToPay` + `cancelQrExpiry`

| Parameter | Required | Description |
|-----------|----------|-------------|
| `amountMinorUnits` | **Mandatory** | The merchant-stated amount — bound into the QR's cryptogram; the merchant's scan charges exactly this or fails. |
| `onExpired` | Optional | Fired **once, on the main thread**, when the QR lapses — blank or replace the code (a dimmed QR is still scannable). A new render supersedes the watch; `cancelQrExpiry()` stops it (call on screen teardown). |

The SDK raises the authentication sheet itself — **one gesture per QR**; regenerating after expiry is a fresh payment attempt and asks again.

```kotlin
wallet.showQrToPay(amountMinorUnits, onExpired = { blankQr() }) { result ->
    val qr = result.getOrElse { setupError -> throw setupError }   // VeyraError only
    if (qr.responseStatus == ResponseStatus.APPROVED && qr.payload != null) {
        renderQr(qr.payload); watchStoredRow(qr)
    } else {
        // NOT_SENT: no QR was made — AUTH_CANCELLED / AUTH_FAILED / AUTH_UNAVAILABLE, NO_ACTIVE_CARD,
        // CARD_CANNOT_SHOW_QR, ONLINE_REQUIRED, TOKEN_NOT_ACTIVE, DEVICE_NOT_BOUND…
        showError(qr.message ?: qr.responseStatusReason)
    }
}
// dialog/screen teardown:
wallet.cancelQrExpiry()
```

The result (`PaymentQr`): `responseStatus` / `responseStatusReason` / `message` (the outcome — `APPROVED`, or `NOT_SENT` with the reason, when `payload` and the other QR fields are `null`), `payload` (**render as the QR**), `amountMinorUnits`, `currencyCode` (ISO 4217 numeric, three digits, e.g. `"566"`), `expiresAtEpochMillis`, `transactionHash` — this render's unique hash.

**Do not poll while the QR is on screen. The SDK does.** The QR's history row is created `PENDING` as soon as the QR is shown, and the SDK checks that payment with the gateway by itself, as often as the gateway tells it to. Your screen re-reads the row from `wallet.getTransactions(tokenUniqueReference, …)` (a local read: nothing is sent; the sample reads it once a second), finds it by `transactionHash`, and shows what it says:

| The stored row | What happened | What the screen does |
|---|---|---|
| `authorizationStatus` `PENDING`, `isCharged` `null` | No merchant has charged the QR yet | Keep the QR on screen |
| `authorizationStatus` `PENDING`, `isCharged` `true` | **A merchant charged the QR and the payment has no outcome yet** | **Take the QR down** and show "payment pending - don't pay again"; keep reading the row |
| `authorizationStatus` `ACCEPTED` | Debited, credit queued. Not final | Take the QR down and show "payment accepted"; keep reading the row |
| `authorizationStatus` `APPROVED` / `DECLINED` / `FAILED` | The payment ended | Show the result |

`isCharged` (`Boolean?`) is on `TransactionSummary`: `true` once the gateway has returned a payment for this QR's hash (a merchant charged it), `null` until then and on rows from other rails. It is never `false`.

```kotlin
val hash = qr.transactionHash ?: return
val card = qr.tokenUniqueReference ?: return
while (isActive) {
    delay(1000)
    // A local read. The newest rows are enough: this payment was recorded moments ago.
    val row = wallet.getTransactions(card, limit = 20)
        .firstOrNull { it.transactionHash.equals(hash, ignoreCase = true) } ?: continue
    when (row.authorizationStatus) {
        "APPROVED" -> { onSettled(true); break }
        "DECLINED", "FAILED" -> { onSettled(false); break }
        // Debited, credit queued: the QR is spent. Take it down, say "payment accepted", keep watching.
        "ACCEPTED" -> onAccepted()
        // Still open: charged means the QR is used. Take it down and keep watching.
        else -> if (row.isCharged == true) onChargedPending()
    }
}
```

Finding the row is not the answer (it exists from the moment the QR is shown): only `isCharged`
or a status says the QR was used. **Don't loop `refreshTransactionStatus` or
`reconcilePendingTransactions` here:** they repeat requests the SDK already sends, and on a short
loop they get the wallet throttled (`429`) by the gateway.

#### Scan to pay (merchant QR)

The customer scans a merchant's get-paid QR: **inspect** (on-device verification) → confirm screen → **authenticate** (biometric) → **pay**.

#### `inspectScannedQr`

Synchronous, on-device verification of the scanned payload — gateway signature against the SDK's pinned keys, plus expiry. **Only a verified result may reach your confirm screen; every rejection must end the flow.**

```kotlin
when (val scan = wallet.inspectScannedQr(payload)) {
    is ScanInspection.Verified -> showConfirm(scan.context)   // merchant, amount from the QR
    is ScanInspection.Rejected -> showRejected(
        when (scan.reason) {
            ScanRejectionReason.EXPIRED -> "This payment code has expired"
            else -> "This code could not be verified"        // MALFORMED / MISSING_SIGNATURE / UNKNOWN_KEY / BAD_SIGNATURE
        }
    )
}
```

The verified payment (`VerifiedPayment`, in `scan.context`) carries `merchantName`, `merchantCity`, `amountDisplay` (display string), `amountMinorUnits`, `currencyCode` (three digits, e.g. `"566"`), `txRef`, `expiresAtEpochSeconds` — render these on the confirm screen; the customer never keys an amount.

#### Device authentication (CDCVM) — the SDK asks, you don't

**There is no authentication method to call.** `payScannedContext` and `showQrToPay` raise the
system `BiometricPrompt` sheet themselves — fingerprint or face, falling back to the device's own
PIN/pattern/password in the same sheet — before they build the payment. You cannot build a QR
payment flow that skips it, and you cannot forget to sequence it.

The SDK composes the prompt copy from the payment it is about to make, so the gesture is visibly
bound to what it authorises: *"Confirm payment / Pay ₦5,000.00 to Ada's Store"*. It asks **once per
payment attempt** — a retry, or regenerating an expired QR, asks again.

Three outcomes can come back on the same callback, all `NOT_SENT` (nothing was sent), and they need different UI — branch on `responseStatusReason`:

| `responseStatusReason` | What happened | What to do |
|---|---|---|
| `AUTH_CANCELLED` | The customer dismissed the sheet | Stay put and let them try again — nothing was sent |
| `AUTH_FAILED` | They tried and the device rejected it | Offer a retry |
| `AUTH_UNAVAILABLE` | This device has **no** enrolled biometric *and* **no** screen lock | Send them to system settings; a retry can never succeed |

The sheet appears only **after** the token checks pass, so a token that is out of keys, over its limit
or not active is refused without spending the customer's gesture.

**Changing the wording or the language.** Set these once on `VeyraWalletSdkConfig` — `{amount}` and
`{merchant}` are substituted:

```kotlin
VeyraWalletSdkConfig.builder(/* … */)
    .cdcvmPayPrompt(title = "Authorise payment", subtitle = "Send {amount} to {merchant}")
    .cdcvmShowQrPrompt(title = "Show payment code", subtitle = "Code for {amount}")
    .cdcvmAllowDeviceCredential(true)   // false = biometric only, no PIN fallback
    .build()
```

##### Skipping the sheet after a recent unlock

By default the SDK shows the sheet before **every** QR payment. Set
`requireAdditionalQrAuthenticationPrompt(false)` to skip it when the customer has just unlocked the phone:

```kotlin
VeyraWalletSdkConfig.builder(/* … */)
    .requireAdditionalQrAuthenticationPrompt(false)   // default true: always ask
    .build()
```

| Setting | Phone state | What the customer sees |
|---|---|---|
| `true` (default) | Any | One sheet |
| `false` | Unlocked with a strong biometric or the device PIN/pattern/password in the last 5 minutes, and unlocked now | No sheet |
| `false` | No such recent unlock (or it cannot be confirmed) | One sheet |

The check is made by the phone's secure hardware (the TEE, through the Android Keystore), not by
the SDK or your app. If the hardware cannot confirm the unlock, the sheet is shown — once. A payment
never shows more than one sheet. The outcomes are unchanged: `AUTH_CANCELLED`, `AUTH_FAILED` and
`AUTH_UNAVAILABLE`, all `NOT_SENT`.

> **Tap-to-pay is different.** A contactless tap never asks before paying, whatever this setting —
> there is no moment to show a sheet while the phone is held against the reader. Instead the tap
> needs the phone unlocked now, with a strong biometric or the screen lock used in the last
> 5 minutes; the TEE checks this. A tap without it is refused (the phone buzzes twice), and the SDK
> then shows the device authentication sheet ("Unlock to pay — Then hold your phone to the reader
> again"). Once the customer authenticates, they **tap again** to pay; the refused tap is not
> completed. This section is about the two QR rails only.

#### `payScannedContext`

Pay the verified context with the wallet's **active token**. The SDK raises the authentication sheet
itself first (above). Whatever the gateway states — approved, declined, failed or still pending — also lands in the token's history.

**Branch on `responseStatus`, not on `approved` or the response code.** The callback's `Result` fails only on a [setup error](#1-setup-errors-thrown); every refusal, including those made on the phone before sending (`AUTH_CANCELLED`, `ONLINE_REQUIRED`, `DEVICE_NOT_BOUND`, `NO_NETWORK_CONNECTION`, …), is a `NOT_SENT` outcome — nothing was pushed, so the customer can pay the **same** QR again once the reason is fixed. `RETRY` is handled the same way: the gateway received the push but did not send it to the bank (for example the merchant's account check failed), nothing was charged, and the merchant's QR is live again until it expires, so the customer can pay it again. A merchant QR pays only once, though, and four `RETRY` reasons (`QR_EXPIRED`, `QR_ALREADY_USED`, `AMOUNT_MISMATCH`, `INVALID_REQUEST`) mean this QR can't be paid as presented: ask the merchant for a new code. See [If the same QR is scanned again](#if-the-same-qr-is-scanned-again). The push is a synchronous call, but its *outcome* can still be unknown: the gateway answers `PENDING` when a hop below it timed out (`68`), errored (`06`/`96`) or is still settling (`09`). That is not a refusal — the SDK records the payment as unresolved and keeps polling it until the gateway states a final outcome, which then shows on the history row. `approved` is a convenience for the happy path only (`responseStatus == "APPROVED"`); it is `false` for a pending payment as well as a declined one. `ACCEPTED` is not a refusal either: the customer was debited and the credit to the merchant's bank is queued. Show "Payment accepted - waiting for credit approval" (the outcome's `message`) and don't pay again; `approved` is `false`, and the final status (`APPROVED`, or `FAILED` / `CREDIT_FAILED` when the credit fails and the debit is reversed) arrives on the history row and through `observeTransactionResolved`.

```kotlin
wallet.payScannedContext(ctx) { result ->
    val outcome = result.getOrElse { setupError -> throw setupError }  // VeyraError only
    when (outcome.responseStatus) {
        ResponseStatus.APPROVED -> showApproved(outcome.message)
        ResponseStatus.DECLINED, ResponseStatus.FAILED -> showDeclined(outcome.message, outcome.responseStatusReason)
        // Nothing was charged (NOT_SENT: never reached Veyra; RETRY: not sent to the bank):
        // stay on the confirm screen, say what to fix, let them pay this QR again.
        ResponseStatus.NOT_SENT, ResponseStatus.RETRY ->
            showReasonOnConfirm(outcome.responseStatusReason, outcome.message)
        // Debited; the credit to the merchant's bank is queued. Not final — never pay again.
        ResponseStatus.ACCEPTED -> showAccepted(outcome.message)
        // PENDING, absent or anything else: not yet known. Say so, and point at history —
        // never show a refusal for a payment that may still settle, and never pay again.
        else -> showPending(outcome.responseCode)
    }
}
```

#### `cancelPayment`

`wallet.cancelPayment(merchantOrderId)` cancels the `payScannedContext` of the QR carrying that order
ID (`VerifiedPayment.merchantOrderId`) while it is still on the phone, and answers at once with
a `CancelResult`. A QR that carries no order ID cannot be cancelled. See
[Cancelling a call](#cancelling-a-call).

---

### History, receipts and reconciliation

| Call | What it does | Returns |
|---|---|---|
| `getTransactions(tokenUniqueReference, limit = 50)` | A token's payments, most recent first. Local read | `List<TransactionSummary>` |
| `reconcilePendingTransactions { }` | Asks the backend about every pending payment, once | `ReconcileResult` |
| `refreshTransactionStatus(transactionHash)` | Asks about one pending payment now (`suspend`) | `VeyraLookup<TransactionSummary>` |
| `refreshCreditConfirmation(transactionHash)` | Asks now whether the merchant's bank received the funds (`suspend`) | `VeyraLookup<TransactionSummary>` |
| `processReceipt(qrPayload, expectedTransactionHash?)` | Verifies and stores a scanned merchant receipt | `ReceiptScan` |
| `getReceipts(limit = 100)` | The stored receipts, most recent first | `List<TransactionReceipt>` |
| `getReceiptForTransaction(transactionHash)` | The receipt for one payment | `TransactionReceipt?` |

A `TransactionReceipt` carries `creditTransactionId`: the merchant's credit identifier (NIP session id inter-bank, batch reference intra-bank), when known. The SDK takes it from the wallet's own record of the payment and, failing that, from the merchant's receipt QR; it is `null` when neither knows it. A receipt whose credit id disagrees with the wallet's record is refused `RECEIPT_MISMATCH`.

#### `getTransactions`

The token's full local history across every rail (tap, scanned QR, shown QR), most recent first. No network call. Empty when no token on this device has that reference, or the token has no payments yet. The same name and default (`limit = 50`) as on iOS and React Native.

```kotlin
val transactions = wallet.getTransactions(tokenUniqueReference)          // last 50
val lastFive = wallet.getTransactions(tokenUniqueReference, limit = 5)
```

`TransactionSummary` fields: `merchantName`, `amountMinorUnits`, `currencyCode` (ISO 4217 numeric, three digits, e.g. `"566"`), `tokenUniqueReference` (the token that paid), `authorizationStatus` (`PENDING` / `ACCEPTED` / `APPROVED` / `DECLINED` / `FAILED` / `RETRY` — `RETRY`: the payment reached Veyra but was not sent to the bank, nothing was charged; `null` on legacy rows — treat as indeterminate), `responseCode` (the outcome's code, e.g. `"00"`, `"51"` — verbatim from the rail that resolved the row; `null` until resolved; quote this literal in support conversations), `responseStatusReason` (the outcome's stated cause, e.g. `"INSUFFICIENT_FUNDS"` — a plain string to display, never parse; `null` until resolved), `entryMethod` (`"TAP"`, `"QR_GENERATED"` — showed a QR, `"QR_SCANNED"` — scanned a merchant QR; `null` legacy — show nothing rather than guess), `merchantLocation`, `transactionHash` (join key to a receipt), `localTransactionDateTime` / `atEpochMillis`, `merchantTransactionReference`, `merchantId`, `merchantOrderId` (the merchant's own order/basket id for the sale — the id the merchant's systems know it by, so a customer can quote it at the counter; a scanned-QR row carries it from payment time, tap and generated-QR rows learn it from the status poll, so `null` on a still-open row means "not learned yet", not "no order id"; for display and reconciliation — receipts and status refreshes key off `transactionHash` / `merchantTransactionReference`), plus the five beneficiary-credit fields below.

#### Merchant credit confirmation (wallet side)

Did the money actually reach the merchant's bank? The wallet asks the same question the merchant's own SDK asks about that sale, from the payer's side — **settlement confirmation only**, it never changes or restates the payment outcome.

**The SDK does the checking; your app renders the stored row and listens.** After a payment is approved, the SDK asks the gateway on the [status schedule](#how-the-wallet-sdk-waits), timed from the approval, for up to **30 days**, app-scoped: it keeps going across every screen, and no screen starts or stops it. The answer is written to the stored row and announced through [`observeCreditConfirmation`](#observecreditconfirmation). Read the row when a transaction detail view appears, and update it from the observer while it is up.

These three fields are the **eligibility contract**: they are how you decide whether to render a
credit line at all, and whether you may call `refreshCreditConfirmation` (below). They are not merely
a cue to wait.

| Field | What it means for you |
|---|---|
| `isCreditConfirmationSupported: Boolean?` | **The gate.** `true` ⇒ the merchant's bank is on the confirmation rail, the SDK is polling, and you should render the credit line **and may offer the manual check**. `false`/`null` ⇒ there is nothing to ask — render **no** credit UI for that transaction, and **do not call `refreshCreditConfirmation`**. |
| `creditConfirmationStatus: String?` | `null` = no answer yet (with the gate `true`, that is the "confirming…" state) · `"RECEIVED"` = terminal, the funds are confirmed in the merchant's account · `"UNABLE_TO_CONFIRM"` = the 30-day sweep stopped asking. |
| `creditTransactionId: String?` | The credit leg's id (NIP session id inter-bank, batch reference intra-bank) — **what you quote to a bank** when the merchant says the money never arrived. Display/support only; never pass it back to the SDK, and render it only where the gate above is `true` — a bare id with no confirmation line reads as a promise. |
| `creditedAt: String?` | When the beneficiary bank posted the credit. `"RECEIVED"` only. |
| `bankReference: String?` | The beneficiary bank's own reference for the credit. `"RECEIVED"` only. |

Two things to get right, because they are easy to get wrong in the user's favour and wrong in fact:

- **`"UNABLE_TO_CONFIRM"` does not mean the merchant was not paid.** It means we stopped asking after 30 days. Word it as "could not confirm", never as "not received".
- **No credit line at all is a normal state**, not an error: it means this transaction is not on the rail (an older row recorded before your app updated, a bank that does not support confirmation, or a payment that was not approved). Absence means "we cannot ask".

The same three core fields, with the same meanings, exist on the SoftPOS side of the SDK — so an app that implements both halves reads one contract.

#### How the wallet SDK waits

The wallet waits the same way as the SoftPOS SDK, for an open payment (`PENDING` or `ACCEPTED`) and for an approved payment's credit confirmation (timed from the approval), across every screen while your app is in the foreground. **The gateway sets the pace:** every status and credit-confirmation answer carries a poll table, with bands by the time since the status last changed, an interval and jitter per band, and when to stop. Each wait is counted from when the previous answer came back, so the SDK never has two checks out for one payment. A phone that has never had an answer uses the built-in table (10% jitter, stopping 30 days after the payment); after that it uses the last table it saved:

| Since the last status change | The SDK checks every |
|---|---|
| under 3 minutes | 5 s |
| 3–10 minutes | 20 s |
| 10–30 minutes | 2 minutes |
| 30 minutes–5 hours | 10 minutes |
| 5–24 hours | 1 hour |
| after that | once a day |

**When a check fails.** With no network, the SDK waits the normal gap and asks again. On a `429` it waits as long as the gateway's `Retry-After` says. On any other failure or a timeout, the gap doubles with each failure in a row, up to 8 times the normal gap, and goes back to normal on the next answer or when the app returns to the foreground. A failed check never restarts the clock and never changes the row. A payment handed to a person for reconciliation is checked at most every 2 minutes.

The SDK doesn't ask while your app is in the background; when it returns to the foreground every open payment is checked once at once. At the table's stop the SDK stops asking: an open payment keeps its status, and a credit confirmation is finalised `UNABLE_TO_CONFIRM`.

#### `reconcilePendingTransactions`

Reconcile still-`PENDING` (and `ACCEPTED`) rows against the backend. It asks about **every** open row on the device, so call it on an occasion — on returning to the foreground, on pull-to-refresh, when history is opened — **never on a loop**. A screen waiting for one payment (a [shown QR](#show-qr-to-pay-customer-presented), say) sends nothing: it reads that payment's stored row, which the SDK keeps up to date. A "check now" button for one payment calls [`refreshTransactionStatus`](#refreshtransactionstatus-1) with its hash: one request rather than one per open row. If the gateway throttles (`429`), the pass stops there and the remaining rows wait for the SDK's next sweep.

```kotlin
wallet.reconcilePendingTransactions { result: ReconcileResult ->
    refreshList()                                   // read the updated rows either way
    result.failureReason?.let { showNote(if (it == OutcomeReason.NO_NETWORK_CONNECTION) "You're offline" else "Couldn't check now") }
}
```

The callback always receives a `ReconcileResult` — a read, so it states no status of its own:
`failureReason` (`null` when the reconcile ran; set only when the reconcile itself could not run, e.g.
`NO_NETWORK_CONNECTION`), `message`, and `checked` (`failureReason == null`). A row whose own check
fails is simply left as it is, and the background sweep keeps asking. Only a [setup error](#1-setup-errors-thrown) throws.

#### `refreshTransactionStatus`

```kotlin
// suspend — call from a coroutine. Never throws for anything that happens to the check.
val refresh = wallet.refreshTransactionStatus(summary.transactionHash)
refresh.value?.let { render(it) }      // the row as it now stands (null: no row has that hash)
refresh.failureReason?.let { showNote(if (it == OutcomeReason.NO_NETWORK_CONNECTION) "You're offline" else "Couldn't check now") }
```

`VeyraLookup<TransactionSummary>`: `value` (the row, or `null`), `failureReason` (`null` when the
check was made), `message`, and `checked` (`failureReason == null`) — the same type as iOS and React Native.

The **per-transaction** counterpart to `reconcilePendingTransactions`, which asks about every open
row and reports only whether it could run — this one answers about the row the customer is actually looking at, keyed
by its `transactionHash`.

The SDK checks a pending transaction for you on the [status schedule](#how-the-wallet-sdk-waits), and
**stops after 30 days**. Checking never invents an outcome — a row that ages out simply stops being
asked about and stays `PENDING`. Expose **`refreshTransactionStatus`** in your UI so the customer can ask on demand,
which is the route for anything still pending after the window closes.

The same five rules as the merchant method above apply: show it only while the row is `PENDING` or `ACCEPTED`; it
works past the window and off the sweep's list; it never forces an outcome; a lookup that cannot be
made returns the unchanged row with a `failureReason` (`NO_NETWORK_CONNECTION` when offline) and never
changes the payment; and there is no SDK-side throttle, so disable the button while a call is in flight.

#### `refreshCreditConfirmation`

The SDK checks for beneficiary credit confirmation on the [status schedule](#how-the-wallet-sdk-waits),
timed from the approval, and **stops after 30 days**, finalising the row as `UNABLE_TO_CONFIRM` — which
means "we stopped asking", never "the funds were not received". Expose **`refreshCreditConfirmation`**
in your UI so the user can ask on demand;
it works after the window closes, and a later `RECEIVED` replaces the give-up state.

**Check `isCreditConfirmationSupported` on the transaction first.** Not every merchant's bank is on
this rail. `true` means the SDK is polling and you may offer the manual check; `false`/`null` means
there is nothing to ask — do not call it, and show no credit UI for that transaction. Offer the
action only while

```kotlin
tx.authorizationStatus == "APPROVED" &&
    tx.isCreditConfirmationSupported == true &&
    tx.creditConfirmationStatus != "RECEIVED"
```

```kotlin
// suspend — call from a coroutine. Keyed by the row's transaction hash, never by a credit id.
val refresh: VeyraLookup<TransactionSummary> = wallet.refreshCreditConfirmation(transactionHash)
// refresh.value — the row as it now stands; refresh.failureReason — null when the check was made
```

- **A row outside that predicate is a no-op**, not an error: no request is made and the unchanged row
  comes back.
- **It works past the 30-day window**, including on a row already stamped `UNABLE_TO_CONFIRM` — that
  is the case it exists for. Nothing ever replaces `RECEIVED`.
- **Only a confirmation is written.** Anything else leaves the row exactly as it was.
- **Settlement only.** Nothing on this path can change `authorizationStatus`, `responseCode` or
  `responseStatusReason`.
- **A confirmation it finds fires [`observeCreditConfirmation`](#observecreditconfirmation)**, exactly
  as the background check does.
- **A failed check changes nothing.** When it cannot be made the result carries a `failureReason`
  (e.g. `NO_NETWORK_CONNECTION` when the device is offline) beside the unchanged row. Leave the credit
  line reading "not confirmed yet".

#### `processReceipt` / `getReceipts` / `getReceiptForTransaction`

Scan a merchant's **receipt QR** to store the customer's copy. The SDK decodes, validates that the receipt matches a payment this wallet actually made, de-duplicates and stores it. It is checked on the phone — nothing is sent — and the callback always receives a `ReceiptScan` (the `suspend` variant returns it); only a [setup error](#1-setup-errors-thrown) throws.

| Parameter | Required | Description |
|-----------|----------|-------------|
| `qrPayload` | **Mandatory** | The scanned contents — raw JSON or base64. |
| `expectedTransactionHash` | Optional | Set it when the scan is launched **from a specific transaction's screen** — a receipt for a different transaction is rejected instead of silently attaching elsewhere. `null` = unscoped. |

```kotlin
val base64 = Base64.encodeToString(scanned.toByteArray(), Base64.NO_WRAP)
wallet.processReceipt(base64, expectedTransactionHash = summary.transactionHash) { result: ReceiptScan ->
    when {
        result.stored -> showReceipt(result.receipt!!)                       // APPROVED
        result.responseStatusReason == ReceiptScan.PAYMENT_NOT_CONFIRMED ->
            showError("This payment isn't confirmed yet — scan again shortly")
        else -> showError(result.message ?: "Receipt didn't match this transaction")   // FAILED
    }
}

val receipts = wallet.getReceipts(limit = 100)              // most recent first, local
val receipt  = wallet.getReceiptForTransaction(hash)         // by transactionHash, or null
```

No receipt exists while a payment is `PENDING` or `ACCEPTED` (the merchant's `getReceipt` returns `null` then), so don't offer **Scan receipt** on a transaction until its `authorizationStatus` is final. Only `APPROVED`, `DECLINED` and `FAILED` payments have a receipt; `RETRY` has none. A scan of a payment that isn't final yet ends `FAILED` / `PAYMENT_NOT_CONFIRMED`.

| `ReceiptScan.responseStatus` | `responseStatusReason` | Meaning |
|---|---|---|
| `APPROVED` | — | The receipt belongs to a payment this wallet made, agrees with it, and is stored in `receipt` (`stored == true`) |
| `FAILED` | `INVALID_RECEIPT` | Not a Veyra receipt QR, or one with a missing or unreadable field |
| `FAILED` | `RECEIPT_NOT_FROM_THIS_WALLET` | No payment made by this wallet matches it |
| `FAILED` | `RECEIPT_MISMATCH` | It matches a payment, but its amount, currency, date, merchant, reference or credit transaction id disagree with this wallet's record |
| `FAILED` | `PAYMENT_NOT_CONFIRMED` | The matching payment's outcome is not confirmed yet — scan again shortly |
| `FAILED` | `RECEIPT_FOR_ANOTHER_TRANSACTION` | Scoped scan (`expectedTransactionHash`): the receipt is for a different transaction |
| `FAILED` | `SDK_INTERNAL_ERROR` | The SDK failed inside itself |

---

### Observers

The SDK tells you when stored truth changes. Each observer is one listener for the wallet —
registering again replaces it, its `stopObserving…` call removes it — delivered on the main thread,
with no replay: read the store (`getTokens`, `getTransactions`) when a screen appears. Register them
again after each `initialize`, because a sign-out or a customer switch drops them. The same names
exist on iOS and React Native.

| Call | What it does | Delivers |
|---|---|---|
| `observeTokenStatusChanged { }` / `stopObservingTokenStatusChanged()` | A token's status changed — suspended, reactivated, expired, deactivated | `TokenStatusChangedEvent` |
| `observeTransactionResolved { }` / `stopObservingTransactionResolved()` | A pending payment reached its final outcome | `WalletTransactionResolvedEvent` |
| `observeCreditConfirmation { }` / `stopObservingCreditConfirmation()` | The merchant's bank confirmed it received an approved payment's funds, or the SDK gave up after 30 days | `WalletCreditConfirmationEvent` |
| `observeTokenKeyStateChanged { }` / `stopObservingTokenKeyStateChanged()` | A token ran out of payment keys, or got them back | `TokenKeyStateEvent` |
| `observePaymentRefusals(tokenUniqueReference, …)` / `stopObservingPaymentRefusals(tokenUniqueReference)` | A payment with that token was refused before anything was sent | `WalletPaymentRefusal` (each callback) |

#### `observeTokenStatusChanged`

The sweep can apply `SUSPENDED` while the customer is *looking at* a token screen. Subscribe and you
are told the moment it is applied:

```kotlin
wallet.observeTokenStatusChanged { change ->
    // change.tokenUniqueReference — which card (it fires for any stored card)
    // change.status               — ACTIVE / SUSPENDED / EXPIRED / DEACTIVATED /
    //                               PENDING_ACTIVATION / UNKNOWN
    // change.rawStatus            — the literal as stored; log this one
    // change.canPay               — whether the card can pay right now
    // change.previousStatus       — what it held before, or null if this is its first status
}
```

- **Branch on `canPay`, not on `status`.** It is the same check the SDK's own payment gates use, so a
  status added after your build shipped is correctly reported as *not* payable.
- **Register once, after each `initialize`** — not per token screen (a sign-out or customer switch
  drops it).
- **It does not replay.** Read `getTokens()` at start-up.
- **Only genuine changes fire.** A sweep that re-applies the status a token already had wakes nothing.
- **Last registration wins.** `stopObservingTokenStatusChanged()` stops it. Delivered on the main thread.

The same channel exists with the same name on iOS (`VeyraWallet.shared.observeTokenStatusChanged { … }`)
and React Native (`wallet.observeTokenStatusChanged(listener)`).

#### `observeTransactionResolved`

A wallet payment that gets no immediate answer is stored and polled by the SDK until the backend
settles it — seconds, or days. Unresolved rows are visible in history, so the customer can be
looking at the row at the moment it settles. This is how your app hears it without polling:

```kotlin
wallet.observeTransactionResolved { resolution ->
    // resolution.transactionHash        — which payment (match your row on this)
    // resolution.tokenUniqueReference   — the card that paid
    // resolution.status                 — APPROVED / DECLINED / FAILED, or ACCEPTED once before it (not final; never PENDING)
    // resolution.responseCode           — the wire literal, for receipts and support
    // resolution.reason                 — e.g. INSUFFICIENT_FUNDS — display, never parse
    // resolution.amountMinorUnits, resolution.merchantName
}
```

**This is not the same channel as the merchant SDK's `softpos.observeTransactionResolved`**, and the two
are not interchangeable: that one is the *merchant's* side of a payment and identifies a sale by the
reference the merchant's own app supplied — a value a wallet never sees. The wallet keys on
`transactionHash`.

It also fires once with `status` `ACCEPTED` when the payment becomes accepted (you were debited; the credit to the merchant's bank is queued). That is not final: show "Payment accepted - waiting for credit approval" and keep the row open; a second event carries the final status.

Otherwise it fires only on a genuine `PENDING` (or `ACCEPTED`) → final transition: a poll that leaves the row pending, and a
later write that backfills merchant details onto an already-final row, both wake nothing. Register
once after each `initialize` (a sign-out or customer switch drops it), no replay (read `getTransactions` on appear), last registration wins, delivered
on the main thread. `stopObservingTransactionResolved()` stops it.

#### `observeCreditConfirmation`

Fires when the merchant's bank confirms it received the funds for one of this wallet's approved
payments, or once when the SDK gives up after 30 days. It fires from the SDK's background check and
from [`refreshCreditConfirmation`](#refreshcreditconfirmation-1), after the answer is written to the
stored row:

```kotlin
wallet.observeCreditConfirmation { confirmation: WalletCreditConfirmationEvent ->
    // confirmation.transactionHash       — which payment (match your row on this)
    // confirmation.tokenUniqueReference  — the card that paid
    // confirmation.creditTransactionId   — the credit's id (NIP session id / batch reference)
    // confirmation.status                — "RECEIVED", or "UNABLE_TO_CONFIRM" (a give-up, not "not received")
    // confirmation.amountMinorUnits, confirmation.bankReference, confirmation.creditedAt — RECEIVED only, may be null
}
```

Settlement only: the payment's own status is unchanged (it stays `APPROVED`). Only a change fires: the
same answer again wakes nothing. Register once after each `initialize` (a sign-out or customer
switch drops it), no replay (read the row's `creditConfirmationStatus` on appear), last registration
wins, delivered on the main thread. `stopObservingCreditConfirmation()` stops it. The same channel
exists on iOS (`VeyraWallet.shared.observeCreditConfirmation { … }`) and React Native
(`wallet.observeCreditConfirmation(listener)`).

#### `observeTokenKeyStateChanged`

```kotlin
wallet.observeTokenKeyStateChanged { event: TokenKeyStateEvent ->
    // event.tokenUniqueReference, event.requiresOnline, event.deviceNotBound
}
// stopObservingTokenKeyStateChanged() stops it
```

`requiresOnline` here is **the same value `getTokens()` reports**, so a callback can never contradict
the list you are about to draw. `TokenKeyStateEvent.deviceNotBound` mirrors `Token.deviceNotBound`: render
it as "add this token again on this phone", not as a connect prompt.

**When a greyed-out token can pay again.** When a refresh gives new keys to a token that had none, the SDK
sends this event with `requiresOnline = false`, on the main thread. Reload the token list in the callback
and the token is drawn as payable straight away, while the customer is still on the screen:

```kotlin
wallet.observeTokenKeyStateChanged { event ->
    reloadCards()   // getTokens() already reports the new state
}
```

The event is sent only when the state changes: a refresh of a token that could already pay sends nothing.
This needs SDK 3.0.11 or later. Earlier versions sent it only for the refresh done at sign-in, so a token
could stay grey until the list was next read.

**Know its limit before you word your UI.** It fires when a payment uses a token's last key and when a
refresh gives new keys to a token that had none. Payment keys *also* expire by clock, with no SDK code running — **nothing fires
for that**, and such a token simply reads as `requiresOnline` on your next `getTokens()`. Keep reading
the token list when a screen appears. There is deliberately no API to trigger a key refresh — the SDK
owns when keys are replenished.

#### `observePaymentRefusals`

What each refusal means, and what to tell the payer, is under
[Refused payments](#refused-payments--onrequireonline-onamountexceedcardlimit-and-ondevicenotbound).

Register them per token — the active one, or several, for a wallet list that reflects refusals across
tokens:

```kotlin
wallet.observePaymentRefusals(
    tokenUniqueReference = card.tokenUniqueReference,
    onRequireOnline = { refusal -> promptToConnect(refusal.amountMinorUnits) },
    onAmountExceedCardLimit = { refusal -> offerSmallerAmount(refusal.cardLimitMinorUnits) },
    onDeviceNotBound = { refusal -> promptToAddCardAgain(refusal.tokenUniqueReference) },
)
// when the screen goes:
wallet.stopObservingPaymentRefusals(card.tokenUniqueReference)
```

Each callback receives a `WalletPaymentRefusal` — `type` (`WalletPaymentRefusal.REQUIRE_ONLINE`,
`AMOUNT_EXCEED_CARD_LIMIT` or `DEVICE_NOT_BOUND`), `tokenUniqueReference`, `amountMinorUnits`,
`cardLimitMinorUnits`, `rail` and `message`. Registering the same token again replaces its handlers;
other tokens are unaffected.

---

## Setup — migrating from 3.0.0

The Android signatures keep their 3.0.0 shape: `VeyraSdk.initialize(activity, customerId, VeyraSdkConfig(softpos, wallet), provider)`,
`VeyraSoftPOSSdk.initialize(activity, customerId, config, provider)` and
`VeyraWalletSdk.initialize(context, customerId, config, provider, activity)`. What changed is that
`VeyraSdk.initialize` now sets up and signs in **both** SDKs, so wallet and SoftPOS calls work right
after it, from any screen; payment screens still call their own SDK's `initialize` with themselves,
which is what makes that SDK's NFC follow the screen.
iOS and React Native now take the same `(customerId, config, provider)` order, so the three
platforms' setup code reads alike.

## Wallet — migrating from 3.0.0

The wallet API now has one name, one owner and one shape per operation on Android, iOS and React
Native. Every operation is called on the wallet object (`VeyraWalletSdk`, or `VeyraSdk.wallet`);
`tokenisationService` is gone. The old names are removed, not deprecated. Result types and fields
were renamed too: see [Migrating from 3.0.0 — type and field names](#migrating-from-300--type-and-field-names).

| 3.0.0 | Now |
|---|---|
| `sdk.tokenisationService.<call>(…)` | `wallet.<call>(…)` — every operation below lives on `VeyraWalletSdk` |
| `checkAccountEligibility(params) { }` | `verifyAccount(params) { }` |
| `VerifyAccountParams.Builder(...).numberOfActiveTokens(n)` | Removed — the SDK counts the tokens in the wallet itself |
| `digitizeAccount(TokenizationRequestParams) { TokenisationResponse -> }` | `digitise(DigitiseParams) { DigitiseResult -> }` |
| `TokenizationRequestParams.builder(…)` (ten mandatory) | `DigitiseParams(…)` — six required (`accountNumber`, `institutionCode`, `accountHolderName`, `walletAccountId`, `emailAddress`, `recommendation`); `consumerIdentifier`, `bvn`, `accountHolderAddress`, `mobileNumber` are optional, as on iOS and React Native |
| `walletProviderTokenizationRecommendation` / `walletProviderDeviceScore` / `walletProviderAccountScore` / `walletProviderTokenizationRecommendationReasons` | `recommendation` / `deviceScore` / `accountScore` / `recommendationReasons` |
| `build()` threw `TokenizationRequestValidationException` for a blank required field | `digitise` answers `NOT_SENT` / `INVALID_REQUEST` |
| `TokenisationResponse.activationMethods` / `isSuccess` / `status` / `error` | `DigitiseResult.activationMethods` (`ActivationMethodInfo`, never null) / `responseStatus == "APPROVED"` / removed / removed |
| `requestActivationCode(ref, selectedActivationMethod, preferredActivationChannel, reasonCode) { }` | `requestActivationCode(ref, medium: ActivationMedium, reason: ActivationReason = ADD_CARD) { }` — the channel is the method |
| `ActivationCodeReason.ADD_CARD` / `CHECK_ACCOUNT_ELIGIBILITY` / `OTHER` | `ActivationReason.ADD_CARD` / `VERIFY_ACCOUNT` / `OTHER` |
| `checkTokenStatus(ref) { Result<Boolean> }` | `tokenStatus(ref) { TokenStatusResult -> }` |
| `Token.tokenId` | Removed — use `Token.tokenUniqueReference`, the identifier every wallet call takes |
| `getToken(tokenId)` | `getToken(tokenUniqueReference)` |
| `setActiveToken(tokenId, activity, onTransactionStarted, onTransactionCompleted, onActivationFailed, onRequireOnline, onAmountExceedCardLimit, onDeviceNotBound)` | `setActiveToken(tokenUniqueReference)`. Tap events: `observeTapEvents { WalletTapEvent -> }` once. Refusals: `observePaymentRefusals(tokenUniqueReference, …)`. `onActivationFailed`: the returned `TokenSelection` (`CARD_DATA_MISSING`) |
| `hasProvisioningData(tokenId)` | Removed — `getTokens()` flags such a token with `cardDataMissing`, and `setActiveToken` answers `CARD_DATA_MISSING` for one whose data is gone |
| `payScannedContext(ctx) { Result<MpmPushOutcome> -> }` | `payScannedContext(ctx) { Result<PaymentOutcome> -> }` — same fields |
| `refreshTransactionStatus(hash)` / `refreshCreditConfirmation(hash)` → `TransactionRefresh` (`.transaction`) | → `VeyraLookup<TransactionSummary>` (`.value`) — the type iOS and React Native return |
| `getLastReceipts(limit)` | `getReceipts(limit)` |
| `isPaySessionOpen` (property) | `isPaySessionOpen()` — a function, as on iOS and React Native |
| `tokenisationService.getTransactions(ref, limit)` | `getTransactions(ref, limit)` |
| `TokenLifecycleObserver.onTokenStatusChanged { }` / `.clear()` | `observeTokenStatusChanged { }` / `stopObservingTokenStatusChanged()` |
| `WalletTransactionResolvedObserver.onTransactionResolved { }` / `.clear()` | `observeTransactionResolved { }` / `stopObservingTransactionResolved()` |
| `WalletKeyStateObserver.onKeyStateChanged { }` / `.clear()` | `observeTokenKeyStateChanged { }` / `stopObservingTokenKeyStateChanged()` |
| The observers' `isObserving` | Removed |
| `getTokenRequestorId()` / `getAppVersion()` | Removed — both only echoed the configuration your app supplied |
| `app_version` in your app's `config.xml` | No longer read: set `VeyraWalletSdkConfig.appVersion`, or the SDK sends your package version |

## Migrating from 3.0.0 — type and field names

3.0.1 renames public types and fields so that the names match iOS and React Native. The old names
are **removed**, not deprecated. Amounts in minor units are `amountMinorUnits` everywhere. Currency
codes are ISO 4217 numeric, **three digits** (`"566"`). Every outcome always states `responseStatus`,
as a `String` that is never null.

**Common**

| 3.0.0 | 3.0.1 |
|---|---|
| `co.veyra.common.outcome.ResponseStatus` (status constants) | `co.veyra.common.outcome.ResponseStatus` — the same constants. `OutcomeReason` is unchanged |
| `co.veyra.wallet.sdk.VeyraLookup` | `co.veyra.common.outcome.VeyraLookup` — `value`, `failureReason`, `message`, `checked`; now used by SoftPOS too |
| `VeyraSetupException` / `VeyraSetupCode` | `VeyraError` / `VeyraErrorCode` (`co.veyra.common`) — the same five codes, read from `code` |
| `co.veyra.common.Environment` | `co.veyra.common.VeyraEnvironment` |
| Wallet `Bank` / SoftPOS `NubanBank` | One `co.veyra.common.Bank` (`slug`, `name`, `institutionCode`) |

**SoftPOS**

| 3.0.0 | 3.0.1 |
|---|---|
| `TapResult.transactionCode` | `TapResult.responseCode` — nullable; `null` on `NOT_SENT` |
| `TapResult.responseStatus` (`ResponseStatus` enum, nullable) | `TapResult.responseStatus` (`String`, never null) |
| `TapResult.amount` (minor units as a `String`) | `TapResult.amountMinorUnits` (`Long`) |
| `TapResult.aid` / `cardExpiry` / `transactionType` / `sdkErrorCode` | Removed |
| The SoftPOS `ResponseStatus` enum (`co.veyra.softpos.payment.sdk.payment`) | Removed from every public type — compare with the `ResponseStatus` string constants in `co.veyra.common.outcome` |
| `chargeCustomerQr(…)` → `PaymentResponse` | `chargeCustomerQr(…)` → `CustomerQrChargeOutcome`: `approved`, `responseStatus`, `responseStatusReason`, `responseCode`, `message`, `transactionId`, `merchantTransactionReference`, `merchantOrderId`, `creditTransactionId`, `isCreditConfirmationSupported`, `originalPayment` |
| `CreatedPaymentContext` | `PaymentContextQr` |
| `PaymentContextStatusResult` (`.status`) | `VeyraLookup<PaymentContextStatus>` (`.value`) |
| `CpmInspection` | `CustomerQrInspection` |
| `ScannedCpmQr` | `ScannedCustomerQr` — `dpan`, `tokenExpiryYymm`, `de55` and `currencyNumeric4` are no longer public; new `maskedCard` (`"•••• 1234"`) and `currencyCode` (three digits) |
| `MerchantRegistrationResponse` | `MerchantRegistrationResult` |
| `MerchantStatusResponse` and `MerchantUpdateResponse` | One `MerchantStatusResult`, for `refreshStatus`, `activate`, `deactivate` and `updateMerchant` |
| `StoredMerchantData` | `StoredMerchant` — `getStoredMerchantData()` keeps its name |
| `NubanBankListResponse` | `SettlementBankList` (`banks: List<Bank>`) |
| `TransactionInfo` | `MerchantTransaction` |
| `TransactionInfo.amount` | `MerchantTransaction.amountMinorUnits` |
| `TransactionInfo.transactionStatus` (`TransactionStatus` enum) | `MerchantTransaction.status` (`String`, as the gateway stated it). The `TransactionStatus` enum is gone |
| `TransactionReceiptResult` | `MerchantReceipt` |
| `TransactionReceiptResult.totalAmount` | `MerchantReceipt.totalAmountMinorUnits` |
| `TransactionRefreshResult` (`.transaction`) | `VeyraLookup<MerchantTransaction>` (`.value`) — `refreshTransactionStatus`, `refreshCreditConfirmation` |
| `TransactionStatusResult` (`.items`) | `VeyraLookup<List<TransactionStatus>>` (`.value`) — `getTransactionStatus` |
| `TransactionStatusItem` (`amount`) | `TransactionStatus` (`amountMinorUnits`) — the gateway's record |
| `CreditConfirmationResult` (`.confirmation`) | `VeyraLookup<CreditConfirmation>` (`.value`) — `getCreditConfirmation` |
| `CreditConfirmationResponse` (`creditTransactionStatus`, `amount`) | `CreditConfirmation` (`status`, `amountMinorUnits`) |
| `OrderPaymentLookup` | `VeyraLookup<OrderPaymentStatus>` — `paymentStatus` |
| `OriginalPayment.amount` / `OrderPaymentStatus.amount` / `OrderPaymentAttempt.amount` | `amountMinorUnits` on each |
| The observer event `CreditConfirmation` (`reference`) | `CreditConfirmationEvent` (`merchantTransactionReference`). `CreditConfirmation` now names the bank's answer above |
| `TransactionResolution` (`reference`) | `TransactionResolvedEvent` (`merchantTransactionReference`) |
| `MerchantStatusChange` | `MerchantStatusEvent` |
| `MerchantRegistrationRequest` / `MerchantUpdateRequest` | No longer public — pass `MerchantRegistration` / `MerchantUpdate` |

**Wallet**

| 3.0.0 | 3.0.1 |
|---|---|
| `Token.tokenUniqueReference` (`String?`) | `String` — always set |
| `Token.getMaskedPAN()` | `Token.maskedPan` |
| `Token.getLastFourDigits()` | `Token.panLastFour` |
| `Token.expiryDate` | `Token.expiry` |
| `Token.isActive` (the token payments use) | `Token.isSelected`. `Token.isActive` now means the token is activated and can pay |
| — | `Token.requiresActivation` (new): added, but must be activated before it can pay |
| `Token.statusRaw` | Removed. `Token.status` is the lifecycle `TokenStatus` (`null` = never status-synced) |
| `Token.devicePAN` / `cvv` / `cardType` / `transactions` / `getMaskedCVV()` / `getDisplayCVV()`, and `CardType` | Removed |
| `ActivationMethod` and `DigitiseActivationMethod` | One `ActivationMethodInfo` (`medium`, `contact` — nullable) |
| `CardSelection` | `TokenSelection` |
| `CardKeyState` | `TokenKeyStateEvent` |
| `observeCardKeyStateChanged` / `stopObservingCardKeyStateChanged` | `observeTokenKeyStateChanged` / `stopObservingTokenKeyStateChanged` |
| `TokenStatusChange` (`previousRawStatus`) | `TokenStatusChangedEvent` (`previousStatus`) |
| `WalletTransactionResolution` (`amountInMinorUnit`) | `WalletTransactionResolvedEvent` (`amountMinorUnits`) |
| `RequireOnlineEvent` / `AmountExceedCardLimitEvent` / `DeviceNotBoundEvent` | One `WalletPaymentRefusal` (`type`, `tokenUniqueReference`, `amountMinorUnits`, `cardLimitMinorUnits`, `rail`, `message`); `tokenId` is gone. Each of the three `observePaymentRefusals` callbacks receives a `WalletPaymentRefusal` |
| `MpmScanResult` | `ScanInspection` (`Verified` / `Rejected`) |
| `MpmScanResult.Reason` | `ScanRejectionReason` |
| `VerifiedPaymentContext` | `VerifiedPayment` |
| `VerifiedPaymentContext.amount` / `currencyNumeric` / `expiryEpochSeconds` | `VerifiedPayment.amountDisplay` / `currencyCode` / `expiresAtEpochSeconds` |
| `CpmPaymentQr` (`currencyNumeric`) | `PaymentQr` (`currencyCode`) |
| `ReceiptScanResult` | `ReceiptScan` |
| `TransactionSummary.amountInMinorUnit` | `TransactionSummary.amountMinorUnits` |
| `TransactionSummary.transactionCurrencyCode` (four digits, `"0566"`) | `TransactionSummary.currencyCode` (three digits, `"566"`) |
| `TransactionSummary.pollAttempts` / `notFoundHoldUntilEpochMillis` | No longer public |
| `TransactionReceipt.totalAmount` (`String`) | `TransactionReceipt.totalAmountMinorUnits` (`Long`) |
| `TransactionReceipt.currency` | `TransactionReceipt.currencyCode` (three digits) |
| `TransactionReceipt.storedAtMs` | No longer public |
| `TransactionResponse.amount` / `tokenId` (the wallet tap event) | `TransactionResponse.amountMinorUnits` / `tokenUniqueReference` |
| `DigitiseResult` / `VerifyAccountResponse` | Both gain `isApproved` (`responseStatus == APPROVED`); `DigitiseResult` also gains `requiresActivation`. `responseStatus` is never null on these and on `ActivationCodeResponse`, `ActivateResponse` and `TokenStatusUpdateResponse` |
| `VeyraWalletSdkConfig.walletProviderTokenizationRecommendationStandardVersion` (field and builder) | `recommendationStandardVersion` |
| `VeyraWalletSdkConfig.supports3ds` | Removed |

---

## Cancelling a call

A payment or an add-token can be cancelled **only while its request is still on the phone**. Each
call has one point of no return: the moment its request is handed to the network. Before it, a
cancel stops the call and nothing is sent. After it, the cancel is refused and the call carries on
to its normal result: an approved, declined or pending payment cannot be taken back from the phone.

Every cancel names the call by a **reference you already hold**:

| Call | Cancel with | Reference |
|---|---|---|
| Token tap (`softpos.tap.start`), customer-QR charge (`softpos.chargeCustomerQr`), get-paid QR create (`softpos.createPaymentContext`) | `softpos.cancelPayment(merchantOrderId)` | The `merchantOrderId` the payment was started with. You don't say which rail: the order ID identifies the payment |
| Scan to pay (`wallet.payScannedContext`) | `wallet.cancelPayment(merchantOrderId)` | `VerifiedPayment.merchantOrderId` — the order ID signed into the scanned QR. `null` on a QR that carries none: that payment cannot be cancelled (disable your Cancel button while it is paying) |
| Add a token (`wallet.digitise`) | `wallet.cancelDigitise(clientRequestId)` | The `clientRequestId` you set in `DigitiseParams`. Set none and the SDK generates one, and that add-token cannot be cancelled |

The merchant's and the wallet's payments are kept apart: in a combined app the wallet's
`cancelPayment("ORDER-1")` can never cancel the merchant's own payment with the same order ID.

### API

| Member | Returns | Description |
|---|---|---|
| `softpos.cancelPayment(merchantOrderId: String)` (on `VeyraSoftPOSSdk`) | `CancelResult` | Cancel the merchant payment started with this order ID — tap, customer-QR charge or get-paid QR create — while it is still on the phone. Answers at once, from any thread |
| `wallet.cancelPayment(merchantOrderId: String)` | `CancelResult` | Cancel the scan-to-pay of the QR carrying this order ID while it is still on the phone. Answers at once, from any thread |
| `wallet.cancelDigitise(clientRequestId: String)` | `CancelResult` | Cancel the add-token started with this `clientRequestId` while it is still on the phone. Answers at once, from any thread |
| `CancelResult` | — | `co.veyra.common.cancel.CancelResult`, the answer to a cancel: `CANCELLED`, `TOO_LATE_TO_CANCEL_REQUEST_ALREADY_SENT`, `TOO_LATE_TO_CANCEL_TASK_ALREADY_PROCESSED`, `NO_PAYMENT_IN_PROGRESS_FOR_ORDER_ID`, `NO_DIGITISATION_IN_PROGRESS_FOR_CLIENT_REQUEST_ID` |

### What the cancel answers, and what to show

The cancel answers at once with a `CancelResult`. **That is the answer to the cancel, never the
call's outcome**: the call still delivers its own result to its callback (or return value), exactly
once.

| `CancelResult` | What happened | What your app shows |
|---|---|---|
| `CANCELLED` | The call was stopped before anything was sent. Its result arrives as `NOT_SENT` / `CANCELLED` | Go back to the previous screen when that result arrives. The same order ID or `clientRequestId` can be used again |
| `TOO_LATE_TO_CANCEL_REQUEST_ALREADY_SENT` | The request has already left the phone. The call carries on | "This can no longer be cancelled" — keep waiting, and show the call's own result (approved, declined, pending…) when it arrives |
| `TOO_LATE_TO_CANCEL_TASK_ALREADY_PROCESSED` | The call had already finished | Nothing to do: show the result it delivered |
| `NO_PAYMENT_IN_PROGRESS_FOR_ORDER_ID` | No payment with that order ID is armed or running on this phone (wrong ID, never started, already finished, or a scanned QR with no order ID) | Just go back |
| `NO_DIGITISATION_IN_PROGRESS_FOR_CLIENT_REQUEST_ID` | No add-token with that `clientRequestId` is running (wrong ID, started without one, or already finished) | Just go back |

```kotlin
// Merchant: the Cancel button on the tap / charge / QR waiting screen.
when (softpos.cancelPayment(orderId)) {
    CancelResult.CANCELLED -> Unit                    // the payment's own result is NOT_SENT / CANCELLED → go back there
    CancelResult.TOO_LATE_TO_CANCEL_REQUEST_ALREADY_SENT ->
        showHint("This can no longer be cancelled")   // keep waiting for the result
    CancelResult.TOO_LATE_TO_CANCEL_TASK_ALREADY_PROCESSED -> Unit  // its result is already on screen
    else -> goBack()                                  // nothing in flight under that order ID
}

// …and where the result arrives (the tap's Result event, chargeCustomerQr, createPaymentContext):
if (response.responseStatusReason == OutcomeReason.CANCELLED) {
    goBack()                                          // nothing was charged; the order ID is still unused
    return
}

// Wallet add-card: set your own clientRequestId so the attempt can be cancelled.
val requestId = UUID.randomUUID().toString()
val params = DigitiseParams(/* … */ clientRequestId = requestId)
wallet.digitise(params) { result -> /* … */ }
// Cancel button, while that digitisation is running:
val answer = wallet.cancelDigitise(requestId)

// Wallet scan-to-pay: cancel by the order ID in the QR (no order ID → cannot be cancelled).
verified.merchantOrderId?.let { orderId ->
    val answer = wallet.cancelPayment(orderId)
}
```

The sample's screens (`GetPaidActivity`, `AccountEligibilityActivity`, `ScanToPayActivity`) share one
rule for the answer, in `CancelAnswer.kt`.

### Which steps can be cancelled

Everything **before sending** can be cancelled; **once the request is sent, nothing can**.

| Rail | Cancellable (still on the phone) | Not cancellable (sent) |
|---|---|---|
| Token tap (merchant) | Arming the reader and waiting for a tap; reading the token; the window after the token is read (`TapEvent.CardReadingComplete`) until the request is sent — the token's cryptogram is discarded and never sent later. Keep Cancel visible after `onCardDetected` | From `onSendingRequestOnline` on |
| Customer-QR charge (merchant) | Building the charge | Once the charge is sent |
| Get-paid QR create (merchant) | Building the create request | Once it is sent. A QR that is already live has nothing in flight: the cancel answers `NO_PAYMENT_IN_PROGRESS_FOR_ORDER_ID` — just leave the screen (and call `cancelQrExpiry()`) |
| Scan to pay (wallet) | Checking the token and its keys; the key top-up beforehand; the device authentication sheet; building the payment | Once the payment is sent |
| Add a token (wallet) | Device attestation; building the request | Once the request is sent to the token service |
| Show QR to pay (wallet) | — no wallet-side cancel | The wallet sends nothing: the **merchant's** charge is the request, under an order ID the merchant assigns. Only the merchant can cancel it, with `VeyraSoftPOSSdk.cancelPayment(merchantOrderId)`. Taking the QR off the screen does not stop a merchant who has already scanned it |

If the authentication sheet is showing when a scan-to-pay is cancelled, it stays until the customer
dismisses it, but nothing is paid. When your get-paid screen goes away with a tap still armed, the SDK
ends that tap itself (`NOT_SENT` / `CANCELLED`); a payment that has already been sent runs to its
result, which the SDK records in history.

### A cancelled call ends `NOT_SENT` / `CANCELLED`

A cancel that wins ends the call with `responseStatus` `NOT_SENT`, `responseStatusReason`
`CANCELLED` and no `responseCode`. It is an ordinary `NOT_SENT` outcome — nothing reached Veyra, the
order ID (or `clientRequestId`) is still unused and may be used again. See
[Errors and outcomes](#errors-and-outcomes) and
[Table A](#table-a--outcomes-the-sdk-itself-produces).

### Cancelling: migrating from 2.x

| 2.x | 3.0.0 |
|---|---|
| `cardPaymentService.cancelPendingPayment()` | **Removed.** It cancelled whatever payment happened to be armed. Call `softpos.cancelPayment(merchantOrderId)` with the sale's order ID: it reaches only that payment, works while the token is being read and until the request is sent, and tells you when it is too late |
| No way to cancel a customer-QR charge, a get-paid QR create, a scan to pay or an add-token | `softpos.cancelPayment(merchantOrderId)` (merchant), `wallet.cancelPayment(merchantOrderId)` and `wallet.cancelDigitise(clientRequestId)` (wallet) |
| `clientRequestId` was only a request identifier | It is also the reference `cancelDigitise` names — set one per add-token attempt to make it cancellable |

## Errors and outcomes

Every SDK call ends in one of two ways:

1. **It throws** — only when your app has not set the SDK up correctly. These are bugs in your
   integration, found during development. You fix the code; you never show them to a user. See
   [Setup errors (thrown)](#1-setup-errors-thrown).
2. **It returns an outcome** — for everything that happens while processing a request: approved,
   declined, failed, still pending, not sent to the bank (retry), or never sent. The outcome is always the same fields:
   `responseStatus` and `responseStatusReason`, plus `responseCode` on payments and add token. See
   [Processing outcomes](#2-processing-outcomes-the-response-triple).

### 1. Setup errors (thrown)

**What they mean.** The SDK cannot run the call at all, because of how your app called it. Nothing
was sent. Retrying will never help until the code changes.

**How to use them.** Let them surface in development: crash, log, assert. Fix the integration. Do not
build user-facing screens for them, and do not offer the user a retry.

Android throws one type for all of them: `co.veyra.common.VeyraError`, an
`IllegalStateException` whose `code` (`VeyraErrorCode`) is one of five values. The same five names are
used on iOS and React Native.

| `code` | When it happens | Fix |
|---|---|---|
| `NOT_CONFIGURED` | Any call before `initialize` — including `VeyraSdk.softpos` / `VeyraSdk.wallet` before that member SDK's `initialize`, and a cold process the app has not initialised yet | Initialise the SDK first, at app start, and use the instance `initialize` returns. |
| `NOT_SIGNED_IN` | No customer is signed in: a call that needs the customer's data (tokens, payments, the stored merchant, transactions) after `signOut()`, or before `initialize` named a customer | Call `initialize` with the customer before using the SDK. See [Customers](#customers-signing-in-signing-out-switching). |
| `INVALID_CONFIGURATION` | An unusable provider (none, one that implements both kinds, a `providerType` that doesn't match the interface, a blank `clientId`); a provider of a different kind from an earlier `initialize`; a blank `customerId`; missing required config (environment, payment app provider ID, token requestor ID, recommendation standard version); a `requestTimeoutSeconds` outside 5–60; both SDKs initialised without the `VeyraSdk` facade | Fix the configuration. The message names the exact problem. See [Choosing a provider](#choosing-a-provider) and [Exclusive mode](#exclusive-mode-combined-apps). |
| `SESSION_REQUIRED` | A payment call made without its screen session | Declared on Android for parity; in practice only React Native raises it. The native SDK follows the screen lifecycle itself. |
| `UNSUPPORTED_ON_PLATFORM` | A method this platform can't perform | Declared on Android for parity; it is raised only for a method a platform cannot perform (for example wallet tap-to-pay on iOS). |

```kotlin
try {
    val sdk = VeyraWalletSdk.initialize(context, customerId, config, provider, activity)
    // ... use sdk
} catch (e: VeyraError) {
    when (e.code) {
        VeyraErrorCode.NOT_SIGNED_IN -> goToSignIn()                 // e.g. after signOut()
        else -> {
            Log.e("Veyra", "SDK setup error ${e.code}: ${e.message}")  // a bug to fix, not a user error
            throw e                                                    // let it fail loudly in development
        }
    }
}
```

Two conditions that used to throw are now outcomes, because they can happen in a correctly built app:
the other mode's payment being in flight (combined apps) ends `NOT_SENT` / `MODE_REFUSED`, and a
payment for a merchant that is not registered ends `NOT_SENT` / `MISSING_MANDATORY_CONFIG` (see
[Table A](#table-a--outcomes-the-sdk-itself-produces)).

**Cancelling is not an error.** When you cancel a call (`cancelPayment` / `cancelDigitise`, see
[Cancelling a call](#cancelling-a-call)), the `CancelResult` — including "too late"
(`TOO_LATE_TO_CANCEL_REQUEST_ALREADY_SENT`, `TOO_LATE_TO_CANCEL_TASK_ALREADY_PROCESSED`) — is the
answer to the cancel, not an error and not an outcome of the call you tried to cancel.

### 2. Processing outcomes (the response triple)

**What they mean.** The SDK ran the call. The outcome tells you what happened and, through the
status, whether to retry and with which order ID.

**How to use them.**

- **Branch on `responseStatus` first, then on `responseStatusReason`.**
- Use `responseCode` only for receipts, disputes and support.
- Never branch on the message text. It is for display and logs.
- Treat a reason you don't recognise as a failure you can't classify: show the message. Never treat
  it as a parse error. New reasons are added without notice, and `responseStatusReason` is a plain
  `String` so that a new one always reaches you.

#### Where the triple lives on Android

The three fields have the same meaning everywhere. A few result types name them differently:

| Call | Result type | Code | Status | Reason |
|---|---|---|---|---|
| `softpos.tap.start(...)` (tap) → `TapEvent.Result` | `TapResult` | `responseCode` | `responseStatus` | `responseStatusReason` |
| `softpos.chargeCustomerQr(...)` (customer QR) | `CustomerQrChargeOutcome` | `responseCode` | `responseStatus` | `responseStatusReason` |
| `softpos.inspectCustomerQr(...)` | `CustomerQrInspection` | — | `responseStatus` | `responseStatusReason` |
| `softpos.createPaymentContext(...)` (merchant QR) | `PaymentContextQr` | — | `responseStatus` | `responseStatusReason` |
| `softpos.contextStatus(txRef)` (merchant QR) | `VeyraLookup<PaymentContextStatus>` → `value` (`PaymentContextStatus`) | `responseCode` | `responseStatus` | `responseStatusReason` |
| `softpos.register` | `MerchantRegistrationResult` | — | `responseStatus` | `responseStatusReason` |
| `softpos.refreshStatus` / `activate` / `deactivate` | `MerchantStatusResult` | — | `responseStatus` | `responseStatusReason` |
| `softpos.updateMerchant` | `MerchantStatusResult` | — | `responseStatus` | `responseStatusReason` |
| `softpos.getBanks` | `SettlementBankList` | — | `responseStatus` | `responseStatusReason` |
| `softpos.getTransaction` / `getTransactions` | `MerchantTransaction` | `responseCode` | `status` | `responseStatusReason` |
| `softpos.refreshTransactionStatus` / `refreshCreditConfirmation` | `VeyraLookup<MerchantTransaction>` | (on `value`) | (on `value`) | `failureReason` when the check could not be made |
| `softpos.getTransactionStatus` | `VeyraLookup<List<TransactionStatus>>` → `value` | `responseCode` | `responseStatus` | `failureReason` when the lookup could not be made |
| `softpos.paymentStatus(merchantOrderId)` (look up an order) | `VeyraLookup<OrderPaymentStatus>` → `value` (`OrderPaymentStatus`) | `responseCode` (the deciding attempt's) | `responseStatus` (the **order's**) | `responseStatusReason`; `failureReason` on the lookup when the gateway could not be asked |
| `softpos.observeTransactionResolved` | `TransactionResolvedEvent` | `responseCode` | `status` | `reason` |
| `wallet.payScannedContext(ctx)` (scan to pay) | `PaymentOutcome` | `responseCode` | `responseStatus` | `responseStatusReason` |
| `wallet.showQrToPay(...)` | `PaymentQr` | — | `responseStatus` | `responseStatusReason` |
| `getTransactions(...)` (wallet history) | `TransactionSummary` | `responseCode` | `authorizationStatus` | `responseStatusReason` |
| `wallet.refreshTransactionStatus` / `refreshCreditConfirmation` | `VeyraLookup<TransactionSummary>` | (on `value`) | (on `value`) | `failureReason` when the check could not be made |
| `digitise(...)` (add token) | `DigitiseResult` | add-token decision | `responseStatus` | `responseStatusReason` |
| `verifyAccount(...)` | `VerifyAccountResponse` | issuer decision | `responseStatus` | `responseStatusReason` |
| wallet `getBanks(...)` | `BankList` | — | `responseStatus` | `responseStatusReason` |
| `requestActivationCode(...)` / `activate(...)` | `ActivationCodeResponse` / `ActivateResponse` | — | `responseStatus` | `responseStatusReason` (= the `failureCode` on `FAILED`) |
| `tokenStatus(...)` | `TokenStatusResult` | — | `responseStatus` | `responseStatusReason` |
| `deactivateToken(...)` | `TokenStatusUpdateResponse` | — | `responseStatus` | `responseStatusReason` |
| `setActiveToken(...)` | `TokenSelection` | — | `responseStatus` | `responseStatusReason` |
| `processReceipt(...)` | `ReceiptScan` | — | `responseStatus` | `responseStatusReason` |
| `reconcilePendingTransactions(...)` | `ReconcileResult` | — | — (a read) | `failureReason` when the reconcile could not run |

Status values are plain strings on every type, and `responseStatus` is never null on an outcome.
Compare them with the constants in `co.veyra.common.outcome.ResponseStatus` (`APPROVED`, `DECLINED`,
`FAILED`, `PENDING`, `RETRY`, `NOT_SENT`); the reasons the SDK itself originates are constants in
`OutcomeReason`, in the same package.

On `DigitiseResult` and `VerifyAccountResponse`, `responseCode` is **not** an ISO payment code:
it is the add-token decision (`APPROVED` / `APPROVE_REQUIRE_AUTH` / `DECLINED` — see
[Table C](#table-c--veyra-token-service-wallet-add-token-activation-tokens)). The activation calls also
keep a typed `failureCode` (see [Activation](#activation--responsestatus--failurecode)).

**Two things are deliberately not outcomes.** The wallet tap's `WalletTapEvent.TransactionCompleted`
(`APPROVED` / `DECLINED` / `ERROR`) is a token-reading event — no call reaches Veyra; the payment's
outcome arrives later on the history row and through `observeTransactionResolved` (see
[Wallet tap](#wallet-tap--transactioncompleted)). And the status checks
(`refreshTransactionStatus` / `refreshCreditConfirmation`, and the order lookup `paymentStatus`) state
**no** status of their own when they cannot be made — the status there is the payment's (or the
order's) — so they return the unchanged row, or what the phone holds, with a `failureReason` instead.

#### The seven statuses

| `responseStatus` | What it means | Did the request reach Veyra? | Merchant order ID reusable? (payments) | What your app does |
|---|---|---|---|---|
| `APPROVED` | It was done | Yes | **No** — the order is paid | Complete the sale / show the token |
| `DECLINED` | It was done, and someone with authority refused (issuer, bank, risk rules). No money moved | Yes | Yes | Show the reason. Don't retry automatically; the customer may try another token or method under the **same** order ID |
| `FAILED` | Veyra received it and didn't perform it, and retrying with the same reference won't help. For payments that is mainly `94`: the order is already paid or possibly paid | Yes | Yes, except after `94` | Fix what the reason names. After `94`, don't take another payment for the order |
| `PENDING` | It may have been done; the outcome is not known yet | Maybe | **No** — it might be paid | **Never retry.** The SDK keeps checking and tells you when it's final (`observeTransactionResolved`); you can also ask with `refreshTransactionStatus(merchantTransactionReference)` |
| `ACCEPTED` | **Payments only.** The customer was debited and the credit to the merchant's bank is queued. **Not final** | Yes | **No** — the customer was debited | **Never retry, and don't release goods yet.** Show "payment accepted". The SDK keeps checking and tells you when it becomes `APPROVED`, or `FAILED` / `CREDIT_FAILED` (the credit failed and the debit was reversed). No receipt and no credit confirmation until then |
| `RETRY` | It reached Veyra, but the payment was never sent to the bank. Nothing was charged | Yes | Yes | Fix what the reason names, then retry with the **same** order ID |
| `NOT_SENT` | **Payments and add token only.** It never reached Veyra (the phone stopped it). Nothing was done | No | Yes | Fix what the reason names (connect, authenticate, …), then retry with the **same** order ID |

**`NOT_SENT` is only for payment processing and add token (digitisation).** The calls that can answer
it: the token tap (`tap.start`), the customer-QR charge (`chargeCustomerQr`), creating
a payment QR (`createPaymentContext`), scan to pay (`payScannedContext`), show QR to pay
(`showQrToPay`) and add token (`digitise`). **Every other call answers `FAILED` with the same reason**
when it stops on the phone or never reaches Veyra — merchant registration, activate / deactivate /
update / status and settlement banks, wallet banks, account eligibility, activation code / activate,
token status, token removal (`deactivateToken`), customer-QR inspection (`inspect`), receipt scan
(`processReceipt`) and token selection (`setActiveToken`). The reasons keep their names
(`NO_NETWORK_CONNECTION`, `SDK_UNABLE_TO_CONNECT`, `NOT_AUTHENTICATED`, `INVALID_REQUEST`,
`MISSING_MANDATORY_CONFIG`, …); only the status differs. `NOT_SENT` exists to tell you a payment or an
add token never happened, so its reference is still unused; a call with no reference to protect has
nothing to gain from it, and a call checked on the phone (inspection, receipt scan, token selection)
never sends anything at all.

**`NOT_SENT` and `RETRY` are handled the same way.** In both, nothing was charged and the retry
carries the same order ID. The only difference is where the attempt stopped, and the reason tells
you: `NOT_SENT` stopped on the phone (`NO_NETWORK_CONNECTION`, `CARD_READ_FAILED`, …); `RETRY`
stopped inside Veyra, before the bank was asked (`NAME_ENQUIRY_FAILED`,
`ISSUER_SWITCH_NOT_AVAILABLE`, …). A `RETRY` attempt carries the gateway's `responseCode` and is
recorded in history; a `NOT_SENT` one has no code and no history row.

Six rules follow from this table:

- **`NOT_SENT` never has a `responseCode`.** A code only ever means something on the network
  answered, or failed to.
- **`ACCEPTED` is not final, and it is not `PENDING`.** The customer was debited and the credit to the
  merchant's bank is queued. Show it as accepted, never as approved and never as failed; a merchant
  waits for `APPROVED` before releasing goods. See
  [An `ACCEPTED` payment](#an-accepted-payment-the-customer-is-debited-the-credit-is-still-to-come).
- **`PENDING` is never a failure, and it is the only status where the outcome is unknown.** Never
  show it as failed and never charge again. Show "We're checking this payment" and wait for the SDK's
  update. See [Holding a `PENDING` payment](#holding-a-pending-payment-and-being-told-when-it-settles).
- **`RETRY` is final.** The SDK never polls a `RETRY` attempt — there is nothing to wait for.
- **Add a token (digitisation) is different.** There is no reference and no lookup. A digitisation
  that gets no answer ends `FAILED`, never `PENDING`, because the token's keys can never be delivered
  later. Start a new digitisation.
- **Reads are never `PENDING`.** Bank lists, account eligibility, token status and QR inspection
  change nothing, so any no-answer — sent or not — is `FAILED` (`NO_RESPONSE_RECEIVED`,
  `UPSTREAM_ERROR`, `NO_NETWORK_CONNECTION`, …), and retrying as is is always safe. The status
  checks (`refreshTransactionStatus`, `refreshCreditConfirmation`, `reconcilePendingTransactions`,
  `paymentStatus`) state no status at all — only a `failureReason`.

`RETRY` applies to payments only. Calls that are not payments (merchant registration, add token,
activation, bank lookups, QR creation) have no order to retry, so a refusal there stays `FAILED`.

#### The retry rule

| Outcome | Retry? | With which merchant order ID? |
|---|---|---|
| `NOT_SENT` (payments, add token) | Yes, once the reason is fixed (connect, authenticate, tap again…) | The **same** one |
| `RETRY` | Yes, once the reason is fixed (or shortly, for `ISSUER_SWITCH_NOT_AVAILABLE`) | The **same** one |
| `FAILED` | Only after fixing what the reason names. Never after `94` | The **same** one (after `94` the order is already paid or still being confirmed) |
| `DECLINED` | Not automatically; another token or method is the customer's choice | The **same** one |
| `PENDING` | **Never** — wait for the SDK to resolve it | — |
| `ACCEPTED` | **Never** — the customer was debited. Wait for the SDK to report `APPROVED` or `FAILED` | — (a new attempt is refused `94`) |
| `APPROVED` | — | The order is paid; a new sale gets a new one |

The "same reference" rule is about payments (and add token, which starts again). A call that is not
a payment and ends `FAILED` — no network, not authenticated, an invalid argument — has no reference
to keep: fix what the reason names and call it again.

Add token has no order ID: a `FAILED` or `NOT_SENT` digitisation is simply started again. The sample
shows the pattern in `GetPaidActivity`: it keeps the sale's order ID after an attempt ends `NOT_SENT`,
`RETRY`, `DECLINED` or `FAILED` and offers **Try again** on the same order, drops it after `APPROVED`, `ACCEPTED` or
`PENDING` (or a status it doesn't know), and never offers a retry for `ACCEPTED`, `PENDING` or a `94`. See
[Retrying a payment safely](#retrying-a-payment-safely).

#### The merchant order ID

`merchantOrderId` is **your** id for the sale: the order, basket or invoice in your POS. The SDK mints
a new `merchantTransactionReference` for every attempt; the order ID is what ties the attempts of one
sale together.

- **An order can have several attempts.** A tap that ends `RETRY`, then a second tap that is
  approved, are two attempts of one order.
- **The same order ID can be used again until the order is paid or possibly paid.** The gateway
  refuses a new attempt — `94` / `FAILED` / `DUPLICATE_MERCHANT_ORDER_ID` — only when the order is
  `APPROVED`, `ACCEPTED` or `PENDING` (including an attempt still in flight). That refusal is what stops a double
  charge.
- **After `DECLINED`, `FAILED`, `RETRY` or `NOT_SENT`, try again under the same order ID** — another
  token after a decline; fix the reason after `FAILED`, `RETRY` or `NOT_SENT`.
- **On a `94`, read `originalPayment`.** It is the attempt that holds the order:
  `originalPayment.responseStatus` `APPROVED` means the order is already paid; `ACCEPTED` means the
  customer was debited and the payment is waiting for approval; `PENDING` means a
  payment for it is still being confirmed. In every case, don't take another payment for it. The SDK's
  `message` says which.

##### An order's status comes from all its attempts

When an order has several attempts, Veyra decides the order's status with a fixed precedence, never
"the latest attempt wins" — a later attempt must never hide a payment that went through or might
have:

| Rank | Rule | The order is… |
|---|---|---|
| 1 | any attempt `APPROVED` | `APPROVED` — paid |
| 2 | otherwise, any attempt `ACCEPTED` | `ACCEPTED` — debited; waiting for the credit to be approved |
| 3 | otherwise, any attempt `PENDING` (including one still in flight) | `PENDING` — might be paid |
| 4 | otherwise, the **latest** attempt | that attempt's status: `DECLINED`, `FAILED` or `RETRY` |
| 5 | no attempts | not found: `25` / `RETRY` / `UNABLE_TO_LOCATE_RECORD` — nothing was charged, the order can be paid |

The attempt that sets the order's status is the **deciding attempt**: the approved one, else the
accepted one, else the pending one, else the latest. It is the attempt the gateway returns as `originalPayment` on a `94`,
and the rule is exactly when a new attempt is refused: ranks 1 and 2 refuse it, ranks 3 and 4 allow
it. A `RETRY` order means "nothing was debited; this order can be paid again".

Your own history shows the attempts: every attempt that reached Veyra is a row in
`getTransactions()` — `RETRY` ones included — carrying the order ID in `merchantOrderId`. Group
the rows by `merchantOrderId` to show a sale with all its tries, and apply the table above to the
group to label the sale. To have the SDK apply it — including attempts this phone never recorded —
call `softpos.paymentStatus(merchantOrderId)`; see
[Looking up a payment](#looking-up-a-payment).

#### Handling an outcome in code

Branch on the status first — it decides what happens next — and only then on the reason, for the
words and for the few reasons that need their own UI:

```kotlin
import co.veyra.common.outcome.OutcomeReason
import co.veyra.common.outcome.ResponseStatus

// Your POS order id for the sale on screen: one per sale, kept across every attempt.
// The gateway refuses a reused one only while the order is APPROVED, ACCEPTED or PENDING, so reusing it is
// always safe — the worst case is a 94 that tells you the order is already paid.
private var saleOrderId: String? = null

fun startNewSale() { saleOrderId = newOrderIdFromYourPos() }

fun charge(amountMinor: Long) {
    softpos.tap.start(TapRequest(amountMinorUnits = amountMinor, merchantOrderId = saleOrderId!!)) { event ->
        if (event is TapEvent.Result) onOutcome(event.result)
    }
}

fun onOutcome(response: TapResult) {
    when (response.responseStatus) {
        ResponseStatus.APPROVED -> showApproved(response.merchantTransactionReference)   // order paid
        ResponseStatus.DECLINED -> showDeclined(response.message)       // another card, same order id
        ResponseStatus.FAILED -> when (response.responseStatusReason) {
            "DUPLICATE_MERCHANT_ORDER_ID" ->                              // don't take another payment
                when (response.originalPayment?.responseStatus) {
                    "PENDING" -> showStillConfirming()
                    "ACCEPTED" -> showAcceptedWaiting()
                    else -> showAlreadyPaid()
                }
            else -> showFailed(response.message, retry = true)            // fix the reason; same order id
        }
        // Nothing was charged. NOT_SENT stopped on the phone, RETRY inside Veyra before the bank.
        // Same handling: say what to fix, retry with the SAME order id.
        ResponseStatus.NOT_SENT, ResponseStatus.RETRY -> when (response.responseStatusReason) {
            OutcomeReason.CANCELLED -> return                             // your own cancel — not a result
            OutcomeReason.NO_NETWORK_CONNECTION -> showNotCharged("Connect to the internet", retry = true)
            OutcomeReason.CARD_READ_FAILED -> showNotCharged("Ask the customer to tap again", retry = true)
            "MODE_REFUSED" -> showNotCharged("Finish the other payment first", retry = true)
            "NAME_ENQUIRY_FAILED", "ACCOUNT_VALIDATION_FAILED" ->
                showNotCharged("Check the merchant's account details, then try again", retry = true)
            "ISSUER_SWITCH_NOT_AVAILABLE" -> showNotCharged("The bank can't be reached — try again shortly", retry = true)
            else -> showNotCharged(response.message, retry = true)
        }
        // Debited, credit queued: not final. No receipt, no retry; wait for APPROVED.
        ResponseStatus.ACCEPTED -> showAccepted(response.message)
        // PENDING, or a status newer than this build: unresolved.
        // Never retry; the SDK resolves it and observeTransactionResolved tells you.
        else -> showPending(response.merchantTransactionReference)
    }
}
```

`response.message` already carries the right sentence for each status — for `RETRY` it is
"Payment not sent to the bank - retry with the same order ID", followed by the reason.

Every other call follows the same pattern with its own result type (see [Where the triple lives](#where-the-triple-lives-on-android));
every result carries the status as a `String`, so compare with `ResponseStatus.*`.

#### Worked example: `RETRY`, then approved under the same order ID

1. The merchant keys ₦325.00 for order `ORDER-42` and the customer taps. Veyra checks the
   merchant's account before asking the bank for the debit, and that check fails. The tap's
   `Result` event carries `responseStatus = RETRY`, `responseStatusReason = "NAME_ENQUIRY_FAILED"`,
   `responseCode = "21"` and the reference `T1-…001`. Nothing was charged.
2. Your app shows "Payment not sent to the bank — try again", keeps `saleOrderId = "ORDER-42"`, and
   offers **Try again**. The attempt is in `getTransactions()` as a `RETRY` row for `ORDER-42`.
   No status check is needed: `RETRY` is final.
3. The merchant taps **Try again**; the app builds a new `TapRequest` with the **same**
   `merchantOrderId = "ORDER-42"`. The SDK mints a new reference, `T1-…002`. The order's status was
   `RETRY` (rank 3), so the gateway accepts the new attempt.
4. The second attempt is approved: `APPROVED` / `00`. History now has two rows for `ORDER-42` —
   `RETRY` (`T1-…001`) and `APPROVED` (`T1-…002`) — and the order is `APPROVED` (rank 1). Any further
   attempt under `ORDER-42` would be refused `94`, with `T1-…002` as `originalPayment`.

#### Table A — Outcomes the SDK itself produces

Rows marked `NOT_SENT` or `FAILED` depend on the call: a payment or an add token answers `NOT_SENT`;
every other call answers `FAILED` with the same reason (see [The seven statuses](#the-seven-statuses)).
The remaining `NOT_SENT` rows are payment-only reasons.

| Status | Code | Reason | When | What your app does |
|---|---|---|---|---|
| `NOT_SENT` or `FAILED` | — | `INVALID_REQUEST` | An argument is invalid (e.g. blank merchant order ID, amount ≤ 0, a missing digitisation field) | Fix the call |
| `NOT_SENT` or `FAILED` | — | `NO_NETWORK_CONNECTION` | The phone has no internet connection | Ask the user to connect; retry (a payment with the same order ID) |
| `NOT_SENT` or `FAILED` | — | `SDK_UNABLE_TO_CONNECT` | The phone is online but could not connect to Veyra | Try again shortly (a payment with the same order ID) |
| `NOT_SENT` or `FAILED` | — | `NOT_AUTHENTICATED` | The SDK could not get credentials (your assertion or proxy provider returned nothing, or the token endpoint refused) | Check your provider; retry |
| `NOT_SENT` | — | `CANCELLED` | Your app cancelled the call before it was sent (`cancelPayment` / `cancelDigitise` answered `CANCELLED`; see [Cancelling a call](#cancelling-a-call)) | Back to the previous screen; the same order ID / `clientRequestId` can be used again |
| `NOT_SENT` | — | `AUTH_CANCELLED` | The customer dismissed the device authentication sheet | Stay on the confirm screen; let them try again |
| `NOT_SENT` | — | `AUTH_FAILED` | Device authentication did not succeed | Stay on the confirm screen |
| `NOT_SENT` | — | `AUTH_UNAVAILABLE` | The device has no screen lock and no biometrics | Send the customer to Settings |
| `NOT_SENT` | — | `ONLINE_REQUIRED` | The token has run out of payment keys | Ask the user to go online; the SDK refreshes the token |
| `NOT_SENT` | — | `TOKEN_NOT_ACTIVE` | The token is not active (e.g. suspended by the issuer) | Show the token's state |
| `NOT_SENT` | — | `AMOUNT_EXCEEDS_CARD_LIMIT` | The amount is larger than this token can pay in one go | Offer a smaller amount or another token |
| `NOT_SENT` | — | `DEVICE_NOT_BOUND` | The token was added on another device | Remove the token and add it again on this phone |
| `NOT_SENT` | — | `MERCHANT_NOT_ACTIVE` | The merchant account is not active | Contact support |
| `NOT_SENT` | — | `MERCHANT_PROFILE_INCOMPLETE` | The merchant's account details are missing | Finish merchant setup |
| `NOT_SENT` (payments) or `FAILED` (other calls) | — | `MISSING_MANDATORY_CONFIG` | The merchant is not registered, or terminal / merchant config is missing | Register the merchant / pass the config |
| `NOT_SENT` | — | `MODE_REFUSED` | Combined apps: the other mode's payment is in flight (e.g. `tap.start` during a wallet payment) | Wait for it to finish, or prompt the user to finish or cancel it |
| `NOT_SENT` | — | `CARD_READ_FAILED` | Token tap: the token could not be read, so the payment ended before anything was sent | Ask the customer to tap again |
| `NOT_SENT` | — | `TRANSACTION_IN_PROGRESS` | Token tap: another payment is already armed or in flight on this device | Finish or cancel it first |
| `NOT_SENT` | — | `NO_ACTIVE_CARD` | Wallet: no token is set as active (e.g. show QR to pay) | Ask the user to choose a token |
| `NOT_SENT` | — | `CARD_CANNOT_SHOW_QR` | Wallet: the active token can't produce a QR | Use another token, or tap |
| `NOT_SENT` | — | `CARD_CANNOT_PAY` | Wallet scan to pay: the active token's material can't make a payment | Remove the token and add it again |
| `FAILED` | — | `NO_RESPONSE_RECEIVED` / `UPSTREAM_ERROR` | **Reads only** (bank lists, eligibility, token status): sent, no usable answer | Retry as is — a read changes nothing |
| `NOT_SENT` or `FAILED` | — | `SDK_INTERNAL_ERROR` | The SDK failed before sending | Report to support; retry is safe |
| `FAILED` | — | `CARD_NOT_FOUND` | Token selection (`setActiveToken`): no token with that id is in this wallet | Refresh the token list |
| `FAILED` | — | `CARD_DATA_MISSING` | Token selection (`setActiveToken`): the token's payment data is not on this phone | Remove the token and add it again |
| `FAILED` | — | `NFC_DISABLED` / `NFC_UNAVAILABLE` / `MODE_REFUSED` / `TAP_ROUTING_REFUSED` / `SCREEN_NOT_ACTIVE` | Opening a pay session (`openPaySession`): tap-to-pay could not be armed — see [the pay session table](#arming-and-disarming-tap-to-pay-pay-session) | Per that table; nothing changed |
| `FAILED` | — | `INVALID_RECEIPT` / `RECEIPT_NOT_FROM_THIS_WALLET` / `RECEIPT_MISMATCH` / `RECEIPT_FOR_ANOTHER_TRANSACTION` | Receipt scan (`processReceipt`): the receipt was refused — see [`processReceipt`](#processreceipt--getreceipts--getreceiptfortransaction) | Show the reason |
| `FAILED` | — | `PAYMENT_NOT_CONFIRMED` | Receipt scan: the matching payment's outcome is not confirmed yet | Scan again shortly |
| `PENDING` | `68` | `NO_RESPONSE_RECEIVED` | The request was sent but no answer came back (timeout, connection lost) | Wait; the SDK resolves it |
| `PENDING` | `06` | `UPSTREAM_ERROR` | Veyra answered with an error or something unreadable | Wait; the SDK resolves it |
| `PENDING` | — | `SDK_INTERNAL_ERROR` | The SDK failed after sending | Wait; the SDK still resolves the payment |
| `FAILED` | — | `NO_RESPONSE_RECEIVED` / `UPSTREAM_ERROR` | **Add token only**: no answer after sending | Start a new digitisation |
| `FAILED` | — | `UNRECOGNISED_RESPONSE_CODE` | **Add token only**: the Veyra token service answered with a code this SDK version doesn't know; the token was discarded, nothing stored | Start a new add token; update the SDK if it persists |

#### The triple is the same on every Veyra service

The triple is not payment-only. Every Veyra service the SDK talks to — the Veyra payment gateway, the
Veyra token service, and through them the switch and the issuer's gateway — answers with the same
fields: `responseStatus` (`APPROVED` / `DECLINED` / `FAILED` / `PENDING`, and `ACCEPTED` and `RETRY` on payments) and `responseStatusReason`,
plus a human `message`. **Payments** also carry `responseCode`, an ISO 8583-style code. **Add token**
carries its own decision in `responseCode`: `APPROVED`, `APPROVE_REQUIRE_AUTH` or `DECLINED` (not an
ISO number). Other non-payment calls carry no `responseCode`. The SDK passes all of these to your app
unchanged.

#### Table B — Payments (Veyra payment gateway; codes from the bank, the issuer's gateway and the switch)

One code always means one reason.

| Code | Status | Reason | Meaning | What your app does |
|---|---|---|---|---|
| `00` | `APPROVED` | `APPROVED` | Approved | Complete |
| `05` | `DECLINED` | `DO_NOT_HONOR` | The bank refused without a specific reason | Show it; another payment method |
| `07` | `RETRY` | `ACCOUNT_VALIDATION_FAILED` | The merchant's (beneficiary) account failed validation before the debit was requested; nothing was charged | Check the merchant's account details, then retry with the same order ID |
| `14` | `DECLINED` | `INVALID_TOKEN` | The token is not valid | The customer should re-add the token |
| `21` | `RETRY` | `NAME_ENQUIRY_FAILED` | The merchant's (beneficiary) account lookup could not be completed; the debit was never requested | Check the merchant's account details, then retry with the same order ID |
| `51` | `DECLINED` | `INSUFFICIENT_FUNDS` | Not enough funds | Another payment method |
| `54` | `DECLINED` | `EXPIRED_CARD_OR_TOKEN` | The token has expired | Re-add the token |
| `58` | `DECLINED` | `DOMAIN_RESTRICTION_FAILED` | The token can't be used this way (wrong channel / domain) | Another payment method |
| `61` | `DECLINED` | `LIMIT_EXCEEDED` | An amount limit was exceeded | Smaller amount |
| `63` | `DECLINED` | `SUSPECTED_FRAUD` | Refused by risk checks | Don't retry |
| `65` | `DECLINED` | `VELOCITY_LIMIT_EXCEEDED` | Too many payments in a short time | Try later |
| `09` | `PENDING` | `TRANSACTION_IN_PROCESS` | Still being processed | Wait |
| `09` | `PENDING` | `TRANSACTION_IN_PROCESS_ESCALATED` | A person is reconciling it | Show "we're looking into this"; the SDK re-checks less often |
| `09` | `ACCEPTED` | `ACCEPTED` | The bank debited the customer and queued the credit to the merchant's bank. **Not final** | Show "payment accepted"; a merchant waits for `APPROVED` before releasing goods. No receipt or credit confirmation yet; never take another payment for the order. The SDK keeps checking |
| `09` | `ACCEPTED` | `TRANSACTION_IN_PROCESS_ESCALATED` | An accepted payment that a person is now reconciling. Still accepted, still not final | Show "we're looking into this"; the SDK re-checks less often |
| `22` | `FAILED` | `CREDIT_FAILED` | An accepted payment's credit to the merchant's bank failed, and the customer's debit was reversed | Say the payment did not complete. No money was kept; the order can be paid again with the same order ID |
| `68` | `PENDING` | `NO_RESPONSE_RECEIVED` | A hop timed out | Wait |
| `06` | `PENDING` | `UPSTREAM_ERROR` | A hop answered with an error | Wait |
| `96` | `PENDING` | `SYSTEM_MALFUNCTION` | The Veyra payment gateway hit an internal error while processing | Wait; the SDK resolves it |
| `12` | `RETRY` | `QR_EXPIRED` | QR payments: the payment code expired before the debit was requested | Show a new QR for the same order ID |
| `12` | `RETRY` | `QR_ALREADY_USED` | Customer QR (SoftPOS `chargeCustomerQr`): the customer's QR was already used for a payment, by this merchant or any other. Nothing was charged, and nothing about the earlier payment is returned. `12` is shared with `QR_EXPIRED`: the reason says which | Ask the customer to show a new QR, then charge it with the same order ID |
| `12` | `RETRY` | `QR_ALREADY_USED` | Merchant QR (wallet `payScannedContext`): the merchant's QR was already used by another token. Nothing was charged, and nothing about the other payment is returned | Ask the merchant for a new QR |
| `13` | `RETRY` | `AMOUNT_MISMATCH` | QR payments: amount or currency doesn't match the code | Show a new QR for the same order ID |
| `25` | `RETRY` | `UNABLE_TO_LOCATE_RECORD` | A status lookup found no such payment | Nothing was charged; the order can be paid (same order ID) |
| `30` | `RETRY` | `INVALID_REQUEST`, or a more specific reason (`CALLER_NOT_AUTHORISED`, `DEVICE_ATTESTATION_FAILED`, `DEVICE_NOT_REGISTERED`) | The gateway refused the request before sending it on (validation, caller or device checks) | Fix the request, then retry with the same order ID. `DEVICE_NOT_REGISTERED`: the payment came from a phone other than the merchant's registered one — update the merchant from this phone (which re-registers it), then retry |
| `91` | `RETRY` | `ISSUER_SWITCH_NOT_AVAILABLE` | Veyra could not reach the bank, so the debit was never requested | Try again shortly with the same order ID |
| `94` | `FAILED` | `DUPLICATE_MERCHANT_ORDER_ID` | The order is already paid or possibly paid: an attempt for this order ID is `APPROVED`, `ACCEPTED` or `PENDING`. `originalPayment` carries that attempt | Do not take another payment for the order. `originalPayment.responseStatus` `PENDING`: still being confirmed; otherwise already paid. The SDK's `message` says which |

`RETRY` keeps the code and reason the stopping point gave; only the status says "nothing was sent to
the bank". A QR payment whose code expired or doesn't match is always `12` / `QR_EXPIRED` or
`13` / `AMOUNT_MISMATCH`, wherever it was caught; branch on the status and reason. `12` is shared by
`QR_EXPIRED` and `QR_ALREADY_USED`: the reason says which. After a `RETRY` on a merchant QR, the QR goes back to unpaid
(`PENDING`) and stays payable until it expires.

**What `FAILED` means for payments now:** Veyra received the request and didn't perform it, and
retrying with the same reference won't help. For payments that is mainly `94`. A `FAILED` payment
doesn't use up the order ID; after `94`, the order is already paid or still being confirmed, so there
is nothing to retry.

Payment status lookup (`refreshTransactionStatus` in either SDK, or the stored row by reference)
returns the stored payment's triple from this table, or `25` / `RETRY` / `UNABLE_TO_LOCATE_RECORD`
(no such payment: nothing was charged, and the order can be paid).
If the lookup itself fails, the result carries a `failureReason` beside the unchanged row and the SDK
keeps asking in the background — a failed lookup is never the payment's outcome.

#### Table C — Veyra token service (wallet: add token, activation, tokens)

Wallet SDK only, grouped by call.

| Call | Status | Code | Reason | Meaning / what your app does |
|---|---|---|---|---|
| Add token (`digitise`) | `APPROVED` | `APPROVED` | — | The token is added and active |
| Add token | `APPROVED` | `APPROVE_REQUIRE_AUTH` | — (or why step-up is needed) | Added, but the customer must activate it; `activationMethods` lists how |
| Add token | `DECLINED` | `DECLINED` | The issuer's reason | The issuer refused this account; show the reason (see [the issuer's causes](#add-a-token--the-issuers-decision-and-causes)) |
| Add token | `DECLINED` | `DECLINED` | `SUSPECTED_FRAUD` | Veyra's fraud checks refused this add token before anything was created; no token is stored. Don't retry automatically; tell the customer the token can't be added and to contact their bank |
| Add token | `FAILED` | — | `INTERNAL_ERROR` | The Veyra token service could not complete it; start a new add token |
| Add token | `FAILED` | — | `NO_RESPONSE_RECEIVED` / `UPSTREAM_ERROR` | No answer (Table A). The token may have been created without reaching the phone: switch it off with `deactivateDigitise(result.clientRequestId)`, then start a new add token |
| Add token | `FAILED` | any other value | `UNRECOGNISED_RESPONSE_CODE` | A code this SDK version doesn't know; the token was discarded (Table A). Start a new add token |
| Add token | `FAILED` | `DECLINED` | `BVN_REQUIRED` | No BVN was sent and your payment app provider is not registered as the account issuer; nothing was created. Collect the customer's BVN and add the token again |
| Add token | `FAILED` | — | `DUPLICATE_CLIENT_REQUEST_ID` | This `clientRequestId` was already used for an add token; nothing was created. Send a new one (or leave it unset so the SDK generates one) |
| Switch off a lost add token (`deactivateDigitise`) | `APPROVED` | — | — | The token the add token created was switched off (or already was); `tokenUniqueReference` names it. Let the customer add the token again |
| Switch off a lost add token | `FAILED` | — | `NO_TOKEN_CREATED` | The add token ended before a token was created — nothing to switch off |
| Switch off a lost add token | `FAILED` | — | `DIGITISATION_NOT_FOUND` | No finished add token with that id from this phone; one still running is not found until it ends — call again after a minute |
| Switch off a lost add token | `FAILED` | — | `TOKEN_STATE_CONFLICT` | The token's status does not allow it to be switched off |
| Switch off a lost add token | `PENDING` | — | `NO_RESPONSE_RECEIVED` / `UPSTREAM_ERROR` | Sent, no usable answer — call again; a repeat is harmless |
| Activation code request (`requestActivationCode`) | `FAILED` | — | `TOKEN_NOT_FOUND`, `ACTIVATION_LOCKED`, `CODE_REQUEST_RATE_LIMITED`, `ACTIVATION_FAILED` | A code can't be sent now. Locked or rate-limited: wait, or contact the issuer |
| Activation code verify (`activate`) | `FAILED` | — | `CODE_INVALID`, `CODE_EXPIRED`, `MAX_ATTEMPTS_EXCEEDED`, `NO_PENDING_ACTIVATION`, `TOKEN_NOT_ACTIVATABLE`, `ACTIVATION_LOCKED`, `TOKEN_NOT_FOUND`, `ACTIVATION_FAILED` | Wrong or expired code: ask again (`attemptsRemaining` is included). Max attempts or locked: remove the token and add it again |
| Remove token (`deactivateToken`) | `FAILED` | — | `TOKEN_NOT_FOUND`, `TOKEN_STATE_CONFLICT` | The token isn't known, or the change isn't allowed from its current state |
| Bank lookup (`getBanks`, `verifyAccount`) | `FAILED` | — | `INVALID_ACCOUNT_NUMBER` | Check the account number |

**Activation on Android.** `ActivationCodeResponse` and `ActivateResponse` carry the outcome in
`responseStatus` / `responseStatusReason` like every other call; on `FAILED` the reason is the failure
code, which is also available typed as `failureCode` (raw value in `failureCodeRaw`) — see
[Activation](#activation--responsestatus--failurecode). When nothing was sent they end `FAILED` with
the reason (e.g. `NO_NETWORK_CONNECTION`) and `failureCode == null` — they are not payments, so never
`NOT_SENT`.

The SDK refreshes a token's payment keys itself; there is no call for it. A refresh refused because
the token is expired or inactive shows up as the token's state (`Token.isActive`,
`Token.requiresOnline`, `Token.deviceNotBound`), never as a result your app receives. An expired token
is never refreshed — add it again.

#### Table D — Veyra payment gateway, non-payment calls (SoftPOS: merchant and QR codes)

SoftPOS SDK only. No `responseCode`. A refusal by the gateway is `FAILED`; the same field checks made
on the phone before sending (a blank merchant name, a missing CAC number for a business, …) also end
`FAILED`, with the same reason name — these calls are not payments, so they never answer `NOT_SENT`. A state change (`activate`, `deactivate`, `updateMerchant`,
registration) that was sent but got no usable answer ends `PENDING` — read the merchant's status
before trying again. A merchant call with no stored merchant ends `FAILED` / `MISSING_MANDATORY_CONFIG` (the QR
code creation, a payment, ends `NOT_SENT` with the same reason).

| Call | Reasons | What your app does |
|---|---|---|
| Merchant registration (`register`) | `MERCHANT_TYPE_REQUIRED`, `MERCHANT_NAME_REQUIRED`, `EMAIL_ADDRESS_REQUIRED`, `PHONE_NUMBER_REQUIRED`, `ACCOUNT_NUMBER_REQUIRED`, `ADDRESS_LINE_1_REQUIRED`, `CITY_REQUIRED`, `BANK_INSTITUTION_CODE_REQUIRED`, `PAYMENT_APP_PROVIDER_ID_REQUIRED`, `CAC_NUMBER_REQUIRED`, `BVN_REQUIRED` (no BVN, and your payment app provider is not registered as the account issuer) | Ask for the missing field |
| Merchant update / status / activate / deactivate (`updateMerchant`, `refreshStatus`, `activate`, `deactivate`) | `MERCHANT_ID_REQUIRED`, `MERCHANT_NOT_FOUND`, `INVALID_REQUEST` (the change is not allowed from the current state), `BVN_REQUIRED` (update only: the merchant would be left with no BVN, and your payment app provider is not registered as the account issuer) | Fix the request / check the merchant's state |
| QR payment code creation (`createPaymentContext`) | `AMOUNT_REQUIRED`, `MERCHANT_NOT_FOUND`, `INVALID_REQUEST`, `DUPLICATE_MERCHANT_ORDER_ID` (includes the original payment), `DEVICE_NOT_REGISTERED` (not the merchant's registered phone) | Fix the request and create it again with the same order ID. A duplicate means the order is already paid or still being confirmed — don't take another payment for it. `DEVICE_NOT_REGISTERED`: update the merchant from this phone first |
| Bank lookup (`getBanks`) | `INVALID_ACCOUNT_NUMBER` | Check the account number |

#### Generic fallbacks (any Veyra service, any call)

`INVALID_REQUEST`, `NOT_FOUND`, `INTERNAL_ERROR` and `AUTHENTICATION_FAILURE`, with status `FAILED` —
used when nothing more specific applies.

#### Where the codes come from

Payment outcomes travel unchanged from the bank, through the issuer's gateway, the switch and the
Veyra payment gateway, to the SDK. No hop re-interprets them, so the code your app sees is the code
the bank gave. The SDK only produces an outcome itself when it got no answer (Table A).

### Handling particular outcomes

#### An `ACCEPTED` payment: the customer is debited, the credit is still to come

Some banks answer a transfer before the money has reached the merchant. They debit the customer,
queue the credit to the merchant's bank, and say so. The payment then comes back with
`responseCode` `09`, `responseStatus` `ACCEPTED` and `responseStatusReason` `ACCEPTED`.

**`ACCEPTED` is not final.** It says more than `PENDING` does (the debit is done; only the credit is
outstanding), but the sale is not complete until the payment is `APPROVED`.

**`ACCEPTED` is not `PENDING`.** `PENDING` means the outcome is unknown: the customer may or may not
have been debited. `ACCEPTED` means the outcome so far is known: the debit happened and only the
credit is outstanding.

**Expect it on inter-bank payments.** `ACCEPTED` arises where the customer's bank and the merchant's
bank differ and the credit travels through the inter-bank network. A payment within one bank is
normally settled in one step and does not answer `ACCEPTED`.

- **Where you see it.** On every payment result: the token tap (`tap.start`), `chargeCustomerQr`, a merchant
  QR (below) and the wallet's `payScannedContext` (`approved` is `false`). Also on history rows
  (`MerchantTransaction.status`, the wallet's `authorizationStatus`), `paymentStatus(merchantOrderId)`
  and `refreshTransactionStatus`.
- **The SDK keeps checking.** It stores the payment and polls it on the same schedule as a `PENDING`
  one, for up to 30 days. You don't poll.
- **What it becomes.** `APPROVED` (`00`) when the credit goes through, or `FAILED` with reason
  `CREDIT_FAILED` (code `22`) when the credit fails: the customer's debit was reversed, so no money was
  kept.
- **Merchant app.** Show "Payment accepted - customer debited. Wait for approval before releasing
  goods" (the SDK's `message`). **Do not release goods until the payment is `APPROVED`.**
- **Wallet app.** Show "Payment accepted - waiting for credit approval". The customer must not pay
  again.
- **No receipt, no credit confirmation.** Hide "View receipt" until the payment is final. Credit
  confirmation starts after `APPROVED`, as it always does.
- **The merchant order ID is held**, exactly as by a `PENDING` payment. Another payment for the order
  is refused `94` / `FAILED` / `DUPLICATE_MERCHANT_ORDER_ID`, and its `originalPayment.responseStatus`
  is `ACCEPTED`. Never take another payment for the order.
- **Check status.** Offer `refreshTransactionStatus` on an accepted row, as you do for a pending one.

**You are told twice.** `observeTransactionResolved`, on the SoftPOS and on the wallet, fires once
with `status` `ACCEPTED` and again with the final status. Keep your waiting state on the first one.
Before this status existed the observer fired only on a final status, so an observer that treats
every event as final must now check for `ACCEPTED`.

```kotlin
// Any merchant rail: the tap's Result, chargeCustomerQr, or a merchant QR (below).
when (result.responseStatus) {
    ResponseStatus.ACCEPTED -> {
        // Debited, credit queued. Not final: no receipt, no credit confirmation, no retry.
        showAccepted(result.message)       // "Payment accepted - customer debited. Wait for approval…"
        waitingFor = result.merchantTransactionReference
    }
    // … APPROVED, DECLINED, FAILED, RETRY, NOT_SENT, PENDING as before
}

softpos.observeTransactionResolved { resolution ->
    if (resolution.merchantTransactionReference != waitingFor) return@observeTransactionResolved
    when (resolution.status) {
        ResponseStatus.ACCEPTED -> showAccepted(null)      // fires once: still waiting
        ResponseStatus.APPROVED -> showApproved(waitingFor) // release goods; receipt and credit confirmation apply now
        else -> showNotCompleted(resolution.reason)        // FAILED / CREDIT_FAILED: the debit was reversed
    }
}

// Merchant QR: in your watch of the sale's stored row
if (softpos.getTransaction(txRef)?.status == ResponseStatus.ACCEPTED) {
    hideQr()                               // it can no longer be paid
    showAccepted(null)
}
```

**A merchant QR.** While the customer's push is only accepted the context is not settled: `isSettled`
stays `false`, and the QR can no longer be paid. The SDK writes `ACCEPTED` onto the stored row, so read
the row (`getTransaction(reference)`) while the QR is up, take the QR down, and show the accepted state.

**`TRANSACTION_IN_PROCESS_ESCALATED`** can replace the reason on an accepted payment that automated
reconciliation has handed to a person. The status stays `ACCEPTED`: keep showing it as accepted, tell
the merchant "we're looking into this", and re-check lazily.

**Keep your default branch.** Code that does not name `ACCEPTED` must fall into the branch for a
status it doesn't know: unresolved, never a refusal, and never a retry.

The sample does this in `GetPaidActivity` (`showAcceptedResult`): every rail lands on the same accepted result page, which holds (no auto-return), hides **View Receipt**, and re-reads the stored row with `getTransaction` until it is final, then shows `APPROVED` or the failure in place. The wallet shows the accepted state in `ScanToPayActivity` and on the shown QR in `PayActivity`.

#### Holding a `PENDING` payment, and being told when it settles

A payment that gets no answer hands you `responseStatus == PENDING`. **That is not a failure and not
a decline** — the payment may well have completed, so the one thing you must not do is charge again.

1. **Stay on the confirmation screen** and show "processing". Do not navigate away and do not print a
   receipt yet.
2. **Let the SDK resolve it.** It stores the transaction and checks it on the status schedule; you do not have to.
3. **Finish when it settles** — from `observeTransactionResolved` (below), or by reading the row with
   `getTransaction(reference)` / `getTransactions()`.

A pending row always converges: it becomes `APPROVED`, `DECLINED`, `FAILED` or `RETRY` when the backend
settles it, or it stays `PENDING`. It never turns into an outcome the SDK made up, and there is no
attempt cap that gives up on it.

**`TRANSACTION_IN_PROCESS_ESCALATED`** is the one reason that changes what *you* do. Automated
reconciliation has stopped and a person will settle the payment. Stop any tight loop of your own,
tell the merchant "we're looking into this", and re-check lazily — next app open, or a long backoff.
It will still resolve; it just will not resolve in seconds.

##### `observeTransactionResolved` — the SDK pushes the answer

```kotlin
softpos.observeTransactionResolved { resolution ->
    // resolution.merchantTransactionReference — which payment (you may have more than one pending)
    // resolution.status       — APPROVED / DECLINED / FAILED / RETRY, or ACCEPTED once before it (not final; never PENDING)
    // resolution.reason       — e.g. INSUFFICIENT_FUNDS
    // resolution.responseCode — the code, for receipts and support
}
```

- **Register once, after each `initialize`** — not per payment. A sign-out or a switch to another
  customer drops the registration, so register again after the `initialize` that signs the customer
  in. It fires for *any* transaction that resolves, including one started in an earlier app session
  and settled by a later poll — the case that matters most is a tap that resolves after your app was
  backgrounded or killed.
- **It does not replay.** If your app was not running when the row settled, nothing is queued for
  you — read `getTransactions()` at start-up. Keep the read path.
- **Last registration wins.** Calling it again *replaces* the previous observer;
  `softpos.stopObservingTransactionResolved()` stops it. If two parts of your app want the answer, fan it
  out yourself from one registration.
- **The tap's `Result` event still fires exactly once**, possibly with `PENDING`. The resolution
  arrives on this separate channel.
- It is delivered on the main thread, like the tap's events.

The same channel exists on the other platforms with the same semantics: iOS
`VeyraSoftPOS.shared.observeTransactionResolved { … }`, React Native
`softpos.observeTransactionResolved(listener)`.

#### Token-read failures — "token not supported, tap again"

A tapped token that cannot be turned into a payment (a foreign card scheme, another phone tapped by
mistake, a token that lost contact) is not a result. **The SDK keeps the reader armed** and fires
`TapEvent.UnsupportedCard` / `TapEvent.CardContactLost` instead; no `Result` is delivered.

**Give the merchant one message** — "Token not supported — try another token" — and keep the waiting
screen up. Don't write per-cause copy, and never end the sale on one. When a token-read failure does
end the payment, it is `NOT_SENT` / `CARD_READ_FAILED`: nothing was sent, so ask for another tap
and keep the same order ID. The message names the token-level cause for support.

#### Wallet tap — `TransactionCompleted`

When the customer's phone is tapped on a terminal, `observeTapEvents` delivers
`WalletTapEvent.TransactionCompleted`, whose `response.status` is:

| Status | Meaning | What to do |
|---|---|---|
| `"APPROVED"` | The token produced an approval cryptogram for the terminal | Show the in-wallet confirmation. This is the **offline leg** — the authorised outcome lands on the token's history row (`authorizationStatus`, with the full triple) once the SDK resolves it. |
| `"DECLINED"` | The token declined the tap (e.g. terminal risk limits, or a refusal below) | Show the decline. |
| `"ERROR"` | The tap could not be processed | Ask the user to tap again. |

The SDK also vibrates the phone itself — once on success, twice on decline or error — so your UI
feedback is supplementary.

#### Refused payments — `onRequireOnline`, `onAmountExceedCardLimit` and `onDeviceNotBound`

A wallet payment can be refused **before anything is sent**, when the token's payment keys cannot
carry it. On the QR rails the outcome is `NOT_SENT` with reason `ONLINE_REQUIRED`,
`AMOUNT_EXCEEDS_CARD_LIMIT` or `DEVICE_NOT_BOUND`. On the tap rail it ends the tap at the protocol
level, so the tap's `TransactionCompleted` event carries `"DECLINED"`. On every rail these callbacks tell you
*why*, because the advice differs:

| Callback | Meaning | What to tell the payer |
|---|---|---|
| `onRequireOnline` | The token's keys need refreshing and the wallet could not reach the server | "Connect to the internet and try again" — this genuinely fixes it |
| `onAmountExceedCardLimit` | The amount is over the token's per-payment cap | "Pay a smaller amount or use another token". **Never say "go online"** — a refreshed key carries the same cap |
| `onDeviceNotBound` | The backend issues this token's payment keys only to the device it was added on, and this is not that device (or the app was reinstalled or its data wiped) | "Add this token again on this phone". Going online does not help, nor does a smaller amount |

Each callback receives a `WalletPaymentRefusal`: `type` (which of the three), `tokenUniqueReference`,
`amountMinorUnits`, `rail` (`"TAP"`, `"CPM_QR"` or `"MPM_QR"`) and `message`. On
`onAmountExceedCardLimit`, `cardLimitMinorUnits` is the cap when the SDK can read it, or `null`; show
the figure only when it is non-null. It is `null` on the other two. Register them with
`wallet.observePaymentRefusals` (below).

**`onDeviceNotBound` is a token state too.** When the SDK's automatic key request is refused this way,
it stops every automatic key request for that token and sets `Token.deviceNotBound`. From then on a
payment on that token is refused before anything is sent, so it is right to grey the token out (see
[Handling token states in your UI](#handling-token-states-in-your-ui)).

**Timing on the tap rail.** `onRequireOnline` arrives at the earliest moment it is actually true:
immediately if the device is already offline, otherwise only after the SDK's automatic background
refresh has failed. If that refresh succeeds — the usual case, within about a second — **nothing
fires** and the next tap simply works. So treat the absence of this callback after a declined tap as
"ask them to tap again".

**These describe the payment, not the token.** `Token.requiresOnline` answers a different question —
"can this token pay *anything* offline?" — and stays `false` for a token that can still make smaller
payments. Don't grey the token out on the strength of one refused amount.

**Refusals are per token.** A handler registered for one token never hears about another's. A refusal
the SDK could not attribute to a token (`tokenUniqueReference` is null) reaches **every** registered
handler. iOS registers with `observePaymentRefusals(forTokenUniqueReference:…)` and React Native with
`wallet.observePaymentRefusals(tokenUniqueReference, listener)`; iOS fires from the QR rails only, having
no tap-to-pay.

##### Registering refusals

Register them with [`observePaymentRefusals`](#observepaymentrefusals) — see the wallet's Observers.

#### Three things end with "get online", and they are not the same

- **`NO_NETWORK_CONNECTION`** (`NOT_SENT` on a payment or add token, `FAILED` on any other call) — the
  *phone* has no connection. Every call fails the same way until the user reconnects. Retrying is
  safe: nothing was sent.
- **`ONLINE_REQUIRED`** (`NOT_SENT`) — the *token* has run out of payment keys. The phone is usually
  online already; the SDK refreshes the token itself, typically within seconds. Don't grey a token out
  on a `NO_NETWORK_CONNECTION` — the token is fine.
- **`91` / `RETRY` / `ISSUER_SWITCH_NOT_AVAILABLE`** — the request reached Veyra, and Veyra could not
  reach the bank, so nothing was charged. The user's connection is not the problem; telling them to
  check it wastes their time. Try again shortly with the same order ID.

### Migrating from 2.x

3.0.0 changes how every call reports what happened. The rules above are the whole model; this is the
checklist for code written against 2.x:

(The names below are the 3.0.0 ones. [Wallet — migrating from 3.0.0](#wallet--migrating-from-300) maps
the wallet calls to the current ones, and
[Migrating from 3.0.0 — type and field names](#migrating-from-300--type-and-field-names) maps the types.)

| 2.x | 3.0.0 |
|---|---|
| `Result<…>` / `onError` / `null` on failure (`getBanks`, `checkAccountEligibility`, `requestActivationCode`, `activate`, `tokenStatus`, `deactivateToken`, merchant `getBanks` / `activate` / `deactivate` / `updateMerchant`, `createContextPayment` — today `getBanks`, `activate`, `deactivate`, `updateMerchant`, `createPaymentContext`) | The callback (or return) is always an outcome type — `BankList`, `VerifyAccountResponse`, `ActivationCodeResponse`, `ActivateResponse`, `TokenStatusResult`, `TokenStatusUpdateResponse`, `NubanBankListResponse`, `MerchantStatusResponse`, `MerchantUpdateResponse`, `CreatedPaymentContext`. Branch on `responseStatus`. |
| `cardPaymentService.cancelPendingPayment()` | Removed: `softpos.cancelPayment(merchantOrderId)`, which answers a `CancelResult` — see [Cancelling a call](#cancelling-migrating-from-2x) |
| `cpmCustomerQrService.inspect` threw `IllegalArgumentException` | `softpos.inspectCustomerQr` returns `CpmInspection`; not a payment QR is `FAILED` / `INVALID_REQUEST` |
| `processReceipt` called back `Result<TransactionReceipt>` (failure on a refused receipt) | Calls back (or, `suspend`, returns) `ReceiptScanResult`: `APPROVED` with `receipt`, or `FAILED` with `INVALID_RECEIPT` / `RECEIPT_NOT_FROM_THIS_WALLET` / `RECEIPT_MISMATCH` / `PAYMENT_NOT_CONFIRMED` / `RECEIPT_FOR_ANOTHER_TRANSACTION` / `SDK_INTERNAL_ERROR` |
| `reconcilePendingTransactions` called back `Result<Unit>` | Calls back `ReconcileResult`: `failureReason` set only when the reconcile could not run |
| `setActiveToken` returned nothing (an unknown token was not reported) | Returns `CardSelection`: `APPROVED`, or `FAILED` / `CARD_NOT_FOUND` / `CARD_DATA_MISSING` (`onActivationFailed` still fires for the latter) |
| A non-payment call stopped on the phone or offline could look like a payment's "never sent" | Only payments and add token answer `NOT_SENT`; every other call answers `FAILED` with the same reason — see [The seven statuses](#the-seven-statuses) |
| `cpmCustomerQrService.charge` threw on a transport failure | `softpos.chargeCustomerQr` always returns `PaymentResponse`; offline is `NOT_SENT` / `NO_NETWORK_CONNECTION` |
| `refreshTransactionStatus` / `refreshCreditConfirmation` threw, or returned the row | Return `TransactionRefreshResult` (SoftPOS) / `TransactionRefresh` (wallet): the row plus `failureReason` |
| `TransactionResponse.sdkErrorCode` | `TapResult.sdkErrorCode`, a deprecated alias. `PAYMENT_CANCELLED` → reason `CANCELLED`; `NFC_MODE_REFUSED` → `MODE_REFUSED`; the token-read codes → `CARD_READ_FAILED`; all `NOT_SENT` |
| `CardPaymentService.typedPreDispatchErrors` | Removed — every pre-dispatch refusal is a `NOT_SENT` outcome with its reason |
| `TokenisationResponse.error` (`TOKENIZATION_ERROR`, `CONFIG_ERROR`, `UNEXPECTED_ERROR`) | Deprecated; those codes are retired. Use `responseStatus` / `responseStatusReason` |
| Matching `message` text (`"Payment cancelled"`, `"NO_NETWORK_CONNECTION"` inside an exception message, `ONLINE_REQUIRED:` prefixes) | Compare `responseStatusReason` with the reason name (`OutcomeReason.*` for the SDK's own) |
| `SdkModeException`, `NoActiveCustomerException`, `IllegalArgumentException` / `IllegalStateException` / `VeyraSdkException(MISSING_MANDATORY_CONFIG)` from `initialize` | One type: `VeyraSetupException` with `code` `NOT_CONFIGURED` / `NOT_SIGNED_IN` / `INVALID_CONFIGURATION` / `SESSION_REQUIRED` / `UNSUPPORTED_ON_PLATFORM`. A mode clash during a payment is now `NOT_SENT` / `MODE_REFUSED` |
| `ResponseStatus` had four values (+ `Unknown`) | It gains `NOT_SENT` and `RETRY`. Add the branches (handle them alike: nothing charged, same order ID): an exhaustive `when` without them no longer compiles |
| Nothing checked a reused merchant order ID: it was never validated, and never refused | An order can have several attempts. The same order ID is refused (`94`) only while the order is `APPROVED`, `ACCEPTED` or `PENDING`; after `DECLINED`, `FAILED`, `RETRY` or `NOT_SENT`, retry with the **same** order ID. See [The merchant order ID](#the-merchant-order-id) |
| Payments stopped before the bank was asked ended `FAILED`: `30` `INVALID_REQUEST`, `12` `QR_EXPIRED`, `13` `AMOUNT_MISMATCH`, `07` `ACCOUNT_VALIDATION_FAILED`, `21` `NAME_ENQUIRY_FAILED`, `91` `ISSUER_SWITCH_NOT_AVAILABLE`; a status lookup with no record was `25` / `FAILED` | The same codes and reasons now come with status `RETRY` (nothing was charged, same order ID); `25` on a lookup is `RETRY`. `FAILED` on a payment is now mainly `94` |
| History rows were `APPROVED` / `DECLINED` / `FAILED` / `PENDING` | `RETRY` rows appear too, one per attempt; group a sale's attempts by `merchantOrderId`. `ACCEPTED` rows appear as well — see [An `ACCEPTED` payment](#an-accepted-payment-the-customer-is-debited-the-credit-is-still-to-come) |

Unchanged: the wallet tap callback `onTransactionCompleted` (`APPROVED` / `DECLINED` / `ERROR`) and the
observers. Fields that only make sense on success (now `PaymentContextQr.txRef` / `mpmPayload` and
the `PaymentQr` fields) are nullable, because the same type also carries a refusal.

### Other status vocabularies (not outcomes)

These fields describe the state of a QR code, a token or a merchant. They are not outcomes of a call,
and they never contradict one.

#### QR context lifecycle — `contextStatus().state`

The SDK reads this state for a displayed QR and writes it onto the sale's stored row; your screen
reads the row (see [`contextStatus`](#contextstatus)) rather than asking for the state itself.

| State | Meaning | What to do |
|---|---|---|
| `PENDING` | QR live, unpaid | Keep the QR on screen. The stored row reads `isQrClaimed` `null` (or `false` after a released claim). |
| `IN_FLIGHT` | A wallet claimed it; settling | Take the QR down and show "payment pending". The stored row reads `isQrClaimed` `true`. |
| `APPROVED` / `DECLINED` | Settled — the triple carries the payment's outcome | Result screen + receipt. The stored row carries the final status. |
| `EXPIRED` | Lapsed unpaid (your `onExpired` callback has blanked the QR) | Offer a fresh QR. An expired context is never recorded in history. |

`state` is the *QR's* lifecycle; `responseStatus` is the *payment's* outcome. Branch on
`responseStatus` for the payment.

#### Add a token — the issuer's decision and causes

`responseCode` on `DigitiseResult` (from `digitise`) and `VerifyAccountResponse` (from
`verifyAccount`) is the **issuer's decision** about this account and device:

| `responseCode` | Meaning | What to do |
|---|---|---|
| `"APPROVED"` | Eligible / provisioned and active | The token is ready — show it in the wallet. |
| `"APPROVE_REQUIRE_AUTH"` | Provisioned, needs activation | Run the activation flow with the returned `activationMethods`. `responseStatusReason` says why step-up is needed. |
| `"DECLINED"` | Refused | Show the reason. The flow ends. |

Any other code ends `FAILED` / `UNRECOGNISED_RESPONSE_CODE` and the token is **discarded** —
nothing provisioned, no token added — even if the response carried full token data.

The issuer states a cause for every non-approval, and you receive it as `responseStatusReason`.
`message` is the same cause worded for a person: display it, but never match on it. **Keep a default
branch** — the list grows without an SDK release.

**Identity did not match — these ask for step-up rather than refusing** (`APPROVE_REQUIRE_AUTH`):

| Cause | The `message` you receive |
|---|---|
| `ACCOUNT_NAME_MISMATCH` | "Account name does not match; step-up authentication required" — on the earlier availability check it is the plain "Account name does not match" |
| `BVN_MISMATCH` | "BVN does not match; step-up authentication required" |
| `ACCOUNT_NOT_LINKED_TO_BVN` | "Account is not linked to the supplied BVN; step-up authentication required" |
| `ACCOUNT_ADDRESS_MISMATCH` | "Account address does not match; step-up authentication required" |

A mismatch usually means the details your app sent do not match the bank's record. The account
holder name, address and BVN you pass are compared with the bank's records, so check what you
collected before telling the customer their bank has a problem.

**The token service refused the request before asking the issuer** (`FAILED`, code `DECLINED` —
nothing was created):

| Cause | The `message` you receive |
|---|---|
| `BVN_REQUIRED` | "BVN is required for this payment app provider" — no `bvn` was sent and your payment app provider is not registered as the account issuer. Collect the customer's BVN and add the token again |

**The account cannot be tokenised** (`DECLINED` — the flow ends):

| Cause | The `message` you receive |
|---|---|
| `ACCOUNT_TYPE_NOT_ALLOWED` | "Account type is not permitted for token digitisation" |
| `JOINT_ACCOUNT_NOT_ALLOWED` | "Joint accounts are not permitted for token digitisation" |
| `ACCOUNT_INACTIVE` | "Account is not active" |
| `ACCOUNT_BLOCKED` | "Account is blocked" |
| `ACCOUNT_CLOSED` | "Account is closed" |
| `ACCOUNT_DND` | "Account has a Do Not Digitise flag" |
| `ACCOUNT_DNC` | "Account has a Do Not Contact flag" |
| `UNKNOWN_ACCOUNT` | "Unable to retrieve account details" |

**This device, wallet or product is not permitted** (`DECLINED` — retrying the same way cannot help):

| Cause | The `message` you receive |
|---|---|
| `DEVICE_NOT_ALLOWED` | "Device type is not permitted" |
| `DEVICE_REGION_NOT_ALLOWED` | "Device region is not permitted" |
| `WALLET_NOT_ALLOWED` | "Wallet is not permitted" |
| `TOKEN_REQUESTOR_NOT_ALLOWED` | "Token requestor is not permitted" |
| `STORAGE_TECH_NOT_ALLOWED` | "Storage technology is not permitted" |
| `ACCOUNT_SOURCE_NOT_ALLOWED` | "Account number source is not permitted" |
| `PAYMENT_APPLICATION_NOT_ALLOWED` | "Payment application is not permitted" |
| `TOKEN_TYPE_NOT_ALLOWED` | "Token type is not permitted" |
| `CUSTOMER_ID_NOT_ALLOWED` | "Customer identifier is not permitted" |
| `MAX_ACTIVE_TOKENS_EXCEEDED` | "Maximum number of active tokens has been exceeded" — the customer must remove a token before adding another |
| `NO_VALID_ACTIVATION_METHOD` | "No valid activation method is available" — the issuer has no way to reach this customer for step-up |

**Risk refused it** (`DECLINED`):

| Cause | The `message` you receive |
|---|---|
| `RISK_SCORE_BELOW_THRESHOLD` | "Risk score exceeds the configured threshold" |
| `WALLET_PROVIDER_DEVICE_SCORE_TOO_LOW` | "Wallet provider device score is too low" |
| `WALLET_PROVIDER_ACCOUNT_SCORE_TOO_LOW` | "Wallet provider account score is too low" |
| `WALLET_PROVIDER_ACCOUNT_NOT_RECOGNISED` | "Wallet provider account could not be recognised" |

The last three are scored partly from what **your app** supplies — the device and account trust
scores, the recommendation and its reasons, and the wallet account identifier. Pass the account's
registered email or phone, never an internal id: the issuer hashes it and compares it with its own
record, so a value the bank does not hold matches nothing.

Anything else — including a cause added after your build — arrives as "Account is not eligible for
tokenisation" / "Account is not available for tokenisation". Show the message; never assume a
specific cause from a `DECLINED` alone.

#### Activation — `responseStatus` + `failureCode`

Branch on `responseStatus` first: `APPROVED` (code sent / token activated), `FAILED` (the issuer
refused — `responseStatusReason` is the failure code; or never sent, e.g. `NO_NETWORK_CONNECTION`
when offline, with `failureCode == null` — retry once connected), `PENDING` (`activate` only: sent, no
usable answer — read the token status before trying again).
`status` (`"SUCCESS"` / `"FAILURE"`) is still populated. On `FAILED`, branch on the typed `failureCode`
(`message` is display text — never match on it):

| `failureCode` | Meaning | What to do |
|---|---|---|
| `CODE_EXPIRED` | Code lapsed; attempts may remain | Offer "resend code". |
| `CODE_INVALID` | Wrong code, attempts remain | Stay on entry; show `attemptsRemaining`. |
| `MAX_ATTEMPTS_EXCEEDED` | The attempt limit for this code is used up | The cycle is closed; honour `recommendDelete` (`MUST`: delete the token and restart add token; `MAY`: advisory). |
| `CODE_REQUEST_RATE_LIMITED` | Too many code requests for this token in the last hour | Disable "resend" with a cool-down message — do **not** end the flow. |
| `NO_PENDING_ACTIVATION` | No live code (never requested, or the pending window lapsed) | Request a code first. |
| `ACTIVATION_LOCKED` | Locked after repeated failed cycles | Terminal — hide both retry and resend; the issuer must unlock; direct the user to their bank. |
| `TOKEN_NOT_FOUND` / `TOKEN_NOT_ACTIVATABLE` | No activatable token behind the reference | End the flow; add the token again or contact the issuer. |
| `INVALID_REQUEST` / `ACTIVATION_FAILED` | Malformed request / activation failed on the server | Show `message`; safe to retry `ACTIVATION_FAILED` later. |
| `UNKNOWN` | A code newer than this SDK | Show `message`; log `failureCodeRaw`. |

#### Token lifecycle statuses

The wallet syncs each token's server status automatically (foreground sweeps and around payments).

| Server status | Effect in the SDK | What to do |
|---|---|---|
| `ACTIVE` | Token pays normally | — |
| `SUSPENDED` / `EXPIRED` / `PENDING_ACTIVATION` | Token refuses to pay (`NOT_SENT` / `TOKEN_NOT_ACTIVE`); `Token.isActive` flips false | Render the token as unavailable. **Not sticky** — a later sync unfreezes it automatically. |
| `DEACTIVATED` | The token and all its on-device material are wiped when your app calls `deactivateToken`, and it disappears from `getTokens()` | Refresh your token list; the user re-adds the token if needed. |

##### Token status changed

See [`observeTokenStatusChanged`](#observetokenstatuschanged) under the wallet's Observers.

##### Token key state changed

See [`observeTokenKeyStateChanged`](#observetokenkeystatechanged) under the wallet's Observers.

#### Merchant statuses

`ACTIVE` / `INACTIVE` / `SUSPENDED` / `DEACTIVATED` (on registration results, status responses and
every payment response's `merchantStatus`). A payment for a merchant that is not `ACTIVE` ends
`NOT_SENT` / `MERCHANT_NOT_ACTIVE` — gate your get-paid entry on `isRegistered` +
`isMerchantActive()` and call `refreshStatus { }` while awaiting activation.

##### `observeMerchantStatusChanged` — the SDK tells you when it changes

```kotlin
softpos.observeMerchantStatusChanged { change ->
    // change.merchantId, change.status, change.previousStatus
    if (!change.canAcceptPayments) disableGetPaid()
}
```

Use it to stop offering to take payments the moment a merchant is deactivated mid-session, and to
catch the **activation** moment after registration without polling yourself. **Branch on
`canAcceptPayments`, not on `status`** — anything that is not `ACTIVE`, including a status newer than
your build, is `false`. Only genuine changes fire, last registration wins (and it is dropped on
sign-out or a customer switch — register again after `initialize`), there is no replay, and delivery
is on the main thread; `softpos.stopObservingMerchantStatusChanged()` stops it. Same channel on iOS
(`VeyraSoftPOS.shared.observeMerchantStatusChanged { … }`) and React Native
(`softpos.observeMerchantStatusChanged(listener)`).

#### History status vocabularies

| Field | Values |
|---|---|
| Wallet `TransactionSummary.authorizationStatus` | `PENDING` (the SDK is still checking) / `ACCEPTED` (debited, the credit to the merchant's bank is queued; not final, still checked) / `APPROVED` / `DECLINED` / `FAILED` / `RETRY` / `null` (old row — outcome not known) |
| Merchant `MerchantTransaction.status` | `APPROVED` / `ACCEPTED` (customer debited, credit queued; not final, the SDK keeps checking) / `DECLINED` / `PENDING` (outcome not known yet, the SDK keeps checking) / `FAILED` / `RETRY` (reached Veyra, not sent to the bank; nothing was debited — retry with the same order id) |
| Credit confirmation (`MerchantTransaction.creditConfirmationStatus`) | `RECEIVED` (funds landed in the merchant's account), `UNABLE_TO_CONFIRM` (30 days passed with no answer), or `null` while unconfirmed — show "not confirmed yet", never "not received". A settlement fact, never a payment outcome |
| Wallet scan rejection (`inspectScannedQr` → `ScanInspection.Rejected`, `reason: ScanRejectionReason`) | `MALFORMED` / `MISSING_SIGNATURE` / `UNKNOWN_KEY` / `BAD_SIGNATURE` (show "couldn't verify this code") / `EXPIRED` (show "code expired — ask the merchant for a fresh one"). Every rejection ends the flow; no payment was attempted |

---

## Data models

Reference for the public models. All are immutable value types; fields not listed here are not public API.

### Shared (`co.veyra.common`)

```kotlin
data class Bank(val slug: String, val name: String, val institutionCode: String)
// co.veyra.common.Bank — one type for the wallet's getBanks and SoftPOS getBanks

data class VeyraLookup<T>(                  // co.veyra.common.outcome — the answer to every read
    val value: T?,                          // the answer; for a refresh, the row as it now stands
    val failureReason: String?,             // null when the check was made
    val message: String?
) { val checked: Boolean }                  // failureReason == null

object ResponseStatus {                     // co.veyra.common.outcome — compare responseStatus with these
    const val APPROVED; const val DECLINED; const val FAILED
    const val PENDING; const val RETRY; const val NOT_SENT
    const val ACCEPTED                      // payments only: debited, credit queued — not final
}
// OutcomeReason (same package): the reasons the SDK itself originates

open class VeyraError(val code: VeyraErrorCode, message: String) : IllegalStateException
enum class VeyraErrorCode { NOT_CONFIGURED, NOT_SIGNED_IN, INVALID_CONFIGURATION, SESSION_REQUIRED, UNSUPPORTED_ON_PLATFORM }
```

### Wallet

```kotlin
data class Token(
    val tokenUniqueReference: String,       // the card's identity for every wallet call
    val maskedPan: String,                  // "**** **** **** 1234" — never more than the last four
    val panLastFour: String,                // "1234"
    val cardHolderName: String,             // "AFRIGO ****1234" — scheme + masked last four, not a person
    val expiry: String,                     // "MM/YY"; "" when the token carries none
    val bankName: String?,                  // from DigitiseParams.bankName; null when none was given
    val cardScheme: CardScheme?,            // IVENTUREPAY, VISA, MASTERCARD, AMEX, DISCOVER, UNKNOWN
    val status: TokenStatus?,               // ACTIVE / PENDING_ACTIVATION / SUSPENDED / DEACTIVATED / EXPIRED / UNKNOWN;
                                            // null = never status-synced. A value this build doesn't know reads as UNKNOWN
    val isActive: Boolean,                  // the token is activated and can pay
    val isSelected: Boolean,                // the token payments use (at most one) — see setActiveToken
    val requiresActivation: Boolean,        // added, but must be activated before it can pay
    val activationMethods: List<ActivationMethodInfo>?,  // how to activate, while requiresActivation
    val requiresOnline: Boolean,            // true: card can't pay until the wallet has been online — grey it out
    val deviceNotBound: Boolean,            // true: keys refused to this device — re-add the card here; requiresOnline is then false
    val cardDataMissing: Boolean            // true: the card's payment data is not on this phone — remove it and add it again
)

data class ActivationMethodInfo(val medium: String, val contact: String?)
// medium: MASKED_EMAIL, MASKED_MOBILE_PHONE, CALL_CENTER_PHONE,
//         AUTOMATED_CALL_CENTER_PHONE, WEBSITE, MOBILE_APPLICATION
// contact: the masked phone/email, phone number, URL or app package to act on

data class BankList(                        // getBanks callback (a read: never PENDING)
    val banks: List<Bank>,                  // empty unless responseStatus == APPROVED
    val responseStatus: String,             // APPROVED / FAILED
    val responseStatusReason: String?,
    val message: String?
)

data class VerifyAccountResponse(           // verifyAccount callback (a read: never PENDING)
    val responseCode: String?,              // the issuer's decision literal
    val message: String?,
    val responseStatus: String,             // APPROVED (eligible) / DECLINED / FAILED — branch on this
    val responseStatusReason: String?       // the issuer's cause on a decline; why, otherwise
) { val isApproved: Boolean }               // responseStatus == APPROVED

data class DigitiseResult(                  // digitise callback
    val tokenUniqueReference: String?,
    val responseCode: String?,              // APPROVED / APPROVE_REQUIRE_AUTH / DECLINED
    val message: String?,
    val responseStatus: String,             // APPROVED / DECLINED / FAILED / NOT_SENT — branch on this first
    val responseStatusReason: String?,      // why — branch on this second; see Errors and outcomes
    val activationMethods: List<ActivationMethodInfo>,  // empty unless activation is needed
    val tokenStored: Boolean                // the card's payment data is on the phone
) {
    val isApproved: Boolean                 // responseStatus == APPROVED
    val requiresActivation: Boolean         // responseCode == APPROVE_REQUIRE_AUTH
}

data class ActivationCodeResponse(
    val tokenUniqueReference: String?,
    val expirationDateTime: String?,        // ISO-8601 — drive the OTP countdown
    val status: String?,                    // SUCCESS / FAILURE
    val message: String?,
    val failureCode: ActivationFailureCode?,  // null on success; UNKNOWN for a code newer than this SDK
    val failureCodeRaw: String?,
    val responseStatus: String,             // APPROVED / FAILED / PENDING — branch on this
    val responseStatusReason: String?       // on FAILED: the failure code (or NO_NETWORK_CONNECTION… when never sent)
)

data class ActivateResponse(
    val tokenUniqueReference: String?,
    val status: String?,                    // SUCCESS / FAILURE
    val message: String?,
    val failureCode: ActivationFailureCode?,  // null on success; UNKNOWN for a code newer than this SDK
    val failureCodeRaw: String?,
    val attemptsRemaining: Int?,            // code attempts left where a cap applies (0 when exhausted/locked)
    val recommendDelete: RecommendDelete?,  // MUST / MAY after an exhausted cycle; null otherwise
    val recommendDeleteRaw: String?,
    val responseStatus: String,             // APPROVED / FAILED / PENDING — branch on this
    val responseStatusReason: String?       // on FAILED: the failure code (or NO_NETWORK_CONNECTION… when never sent)
)

data class TokenStatusUpdateResponse(       // deactivateToken callback
    val tokenUniqueReference: String?, val status: String?, val message: String?,
    val responseStatus: String,             // APPROVED / FAILED / PENDING
    val responseStatusReason: String?
)

data class TokenStatusResult(               // tokenStatus callback (a read: never PENDING)
    val tokenStatus: String?,               // raw lifecycle value
    val responseStatus: String,             // APPROVED / FAILED
    val responseStatusReason: String?, val message: String?
) { val lifecycleStatus: TokenStatus? }     // typed; null unless APPROVED

// refreshTransactionStatus / refreshCreditConfirmation answer VeyraLookup<TransactionSummary> (see Shared)

data class ReconcileResult(                 // reconcilePendingTransactions callback (a read: no status)
    val failureReason: String?,             // null when the reconcile ran; set only when it could not run
    val message: String?
) { val checked: Boolean }                  // failureReason == null

data class TokenSelection(                  // setActiveToken return — on the phone, nothing is sent
    val responseStatus: String,             // APPROVED / FAILED
    val responseStatusReason: String?,      // on FAILED: CARD_NOT_FOUND / CARD_DATA_MISSING
    val message: String?
) { val selected: Boolean }                 // responseStatus == APPROVED

data class ReceiptScan(                     // processReceipt — checked on the phone, nothing is sent
    val receipt: TransactionReceipt?,       // the stored receipt; null unless APPROVED
    val responseStatus: String,             // APPROVED / FAILED
    val responseStatusReason: String?,      // on FAILED: INVALID_RECEIPT / RECEIPT_NOT_FROM_THIS_WALLET /
                                            //   RECEIPT_MISMATCH / PAYMENT_NOT_CONFIRMED /
                                            //   RECEIPT_FOR_ANOTHER_TRANSACTION / SDK_INTERNAL_ERROR
    val message: String?
) { val stored: Boolean }                   // APPROVED with a receipt

data class TransactionSummary(
    val merchantName: String,
    val amountMinorUnits: Long,             // 150000 = ₦1,500.00
    val currencyCode: String?,              // ISO 4217 numeric, three digits, e.g. "566"
    val tokenUniqueReference: String?,      // the card that paid
    val authorizationStatus: String?,       // PENDING / ACCEPTED / APPROVED / DECLINED / FAILED / RETRY; null = legacy
    val responseCode: String?,              // the outcome's code; null until resolved
    val responseStatusReason: String?,      // the outcome's stated cause; null until resolved
    val entryMethod: String?,               // "TAP" / "QR_GENERATED" / "QR_SCANNED"; null = legacy
    val merchantLocation: String?,          // "city, state" when known
    val transactionHash: String?,           // join key to a TransactionReceipt
    val localTransactionDateTime: String?,  // ISO 8601 (tap rows)
    val atEpochMillis: Long?,               // (QR rows)
    val merchantTransactionReference: String?,
    val merchantId: String?,
    val merchantOrderId: String?,           // the merchant's own order id; display only, never a key
    // Beneficiary credit confirmation — settlement only, never the payment outcome.
    val creditTransactionId: String?,            // credit-leg id; display/support only
    val isCreditConfirmationSupported: Boolean?, // THE GATE: true ⇒ SDK is polling, render the line
    val creditConfirmationStatus: String?,       // null = no answer yet / "RECEIVED" / "UNABLE_TO_CONFIRM"
    val creditedAt: String?,                     // when the bank posted the credit (RECEIVED only)
    val bankReference: String?,                  // the bank's own reference   (RECEIVED only)
    val isCharged: Boolean?                      // shown QR: true once a merchant has charged it; null until then
) { fun toJson(): String; companion object { fun fromJson(json: String): TransactionSummary? } }

data class TransactionReceipt(
    val merchantName: String, val merchantId: String?, val merchantAddress: String?,
    val transactionType: String, val transactionStatus: String, val transactionTime: String,
    val totalAmountMinorUnits: Long,        // minor units
    val totalAmountFormatted: String,       // "100.00"
    val currencyCode: String?,              // ISO 4217 numeric, three digits, e.g. "566"
    val maskedToken: String?,
    val merchantTransactionReference: String?,
    val cdcvmApprovedByWallet: Boolean?, val cdcvmOutcome: String?,
    val transactionId: String?, val transactionHash: String?
) { fun toJson(): String; companion object { fun fromJson(json: String): TransactionReceipt? } }

// Tap events (observeTapEvents):
sealed class WalletTapEvent {
    data class TransactionStarted(val tokenUniqueReference: String) : WalletTapEvent()
    data class TransactionCompleted(val response: TransactionResponse) : WalletTapEvent()
}
// The tap outcome inside TransactionCompleted:
data class TransactionResponse(
    val status: String,                     // "APPROVED", "DECLINED", "ERROR"
    val message: String?,
    val amountMinorUnits: Long?,
    val tokenUniqueReference: String?,
    val cardScheme: CardScheme?,
    val reference: String?
) { val isApproved: Boolean; val isDeclined: Boolean; val isError: Boolean }

// Refused payments (observePaymentRefusals) — each callback receives one:
data class WalletPaymentRefusal(
    val type: String,                       // WalletPaymentRefusal.REQUIRE_ONLINE / AMOUNT_EXCEED_CARD_LIMIT / DEVICE_NOT_BOUND
    val tokenUniqueReference: String?,      // null when the SDK could not attribute it to a card
    val amountMinorUnits: Long,
    val cardLimitMinorUnits: Long?,         // amount-over-limit refusals only, when the SDK can read the cap
    val rail: String,                       // "TAP" / "CPM_QR" / "MPM_QR"
    val message: String
)

// Scan-to-pay:
sealed interface ScanInspection {
    data class Verified(val context: VerifiedPayment) : ScanInspection
    data class Rejected(val reason: ScanRejectionReason, val detail: String? = null) : ScanInspection
}
enum class ScanRejectionReason { MALFORMED, MISSING_SIGNATURE, UNKNOWN_KEY, BAD_SIGNATURE, EXPIRED }
data class VerifiedPayment(
    val txRef: String, val merchantId: String, val merchantName: String, val merchantCity: String?,
    val amountDisplay: String,              // display, major units: "5000.00"
    val amountMinorUnits: Long,
    val currencyCode: String,               // ISO 4217 numeric, three digits, e.g. "566"
    val expiresAtEpochSeconds: Long, /* … */
    val merchantOrderId: String?,           // the merchant's order ID signed into the QR; null when it carries none.
                                            // The reference wallet.cancelPayment names.
)
data class PaymentOutcome(                  // payScannedContext callback
    val responseCode: String?,              // "00", "51", "68"… — quote it verbatim
    val responseStatus: String,             // APPROVED · ACCEPTED · DECLINED · FAILED · PENDING · RETRY · NOT_SENT — what the payment IS
    val message: String?,
    val merchantName: String?,              // registered name from the gateway (beats the QR copy)
    val merchantLocation: String?,          // "city, state" from the gateway; null if not supplied
    val responseStatusReason: String?,      // stated cause: INSUFFICIENT_FUNDS, NO_RESPONSE_RECEIVED…
    val creditTransactionId: String?,       // the merchant-bank credit id, when there is one
    val isCreditConfirmationSupported: Boolean?
) { val approved: Boolean }                 // derived: responseStatus == "APPROVED"; false for PENDING and ACCEPTED too

// Show-QR-to-pay:
data class PaymentQr(
    val tokenUniqueReference: String?,
    val payload: String?,                   // render as the QR; null unless responseStatus == APPROVED
    val amountMinorUnits: Long,
    val currencyCode: String?,              // ISO 4217 numeric, three digits, e.g. "566"
    val expiresAtEpochMillis: Long,
    val transactionHash: String?,           // this render's unique hash — match against history to reconcile
    val responseStatus: String,             // APPROVED, or NOT_SENT (no QR made — see the reason)
    val responseStatusReason: String?,      // AUTH_CANCELLED, NO_ACTIVE_CARD, ONLINE_REQUIRED, …
    val message: String?
)
```

`CurrencyUtils` (wallet): `getSymbol(code)`, `formatAmount(minorUnits, code)`, `formatAmountWithCode(minorUnits, code)` — display helpers for ISO 4217 numeric codes. `minorUnits` is a `Long`, matching `TransactionSummary.amountMinorUnits` and `TransactionReceipt.totalAmountMinorUnits`: a 32-bit amount could not carry a payment above ₦21,474,836.47.

### SoftPOS

```kotlin
// getBanks answers a SettlementBankList of co.veyra.common.Bank — the same type as the wallet's.
data class MerchantRegistration(            // register — see the field table under `register`
    val merchantType: MerchantType,         // PERSONAL / BUSINESS
    val merchantName: String, val emailAddress: String, val phoneNumber: String,
    val addressLine1: String, val city: String, val state: String, val countryCode: String,
    val accountNumber: String, val institutionCode: String,
    val addressLine2: String = "", val bvn: String? = null, val cacNumber: String? = null,
    val walletAccountId: String? = null
)
data class MerchantUpdate(                  // update — the stored merchant's new profile
    val merchantName: String, val emailAddress: String, val phoneNumber: String,
    val addressLine1: String, val city: String, val state: String, val countryCode: String,
    val accountNumber: String, val institutionCode: String,
    val addressLine2: String = "", val walletAccountId: String? = null, val bvn: String? = null
)

data class SettlementBankList(              // getBanks callback (a read: never PENDING)
    val banks: List<Bank>, val responseStatus: String, val responseStatusReason: String?, val message: String?
)

data class MerchantRegistrationResult(
    val responseStatus: String,             // APPROVED / FAILED / PENDING — branch on this; always set
    val responseStatusReason: String?,      // e.g. ACCOUNT_NUMBER_REQUIRED, NO_NETWORK_CONNECTION
    val success: Boolean,                   // == (responseStatus == "APPROVED")
    val merchantId: String?, val terminalId: String?, val merchantCategoryCode: String?,
    val countryCode: String?, val acquirerId: String?, val paymentAppProviderId: String?,
    val walletAccountId: String?, val merchantStatus: String?, val message: String?
)
data class MerchantStatusResult(            // refreshStatus / activate / deactivate / updateMerchant callback
    val responseStatus: String,             // always set
    val responseStatusReason: String?, val message: String?,
    val merchantId: String?, val merchantStatus: String?,
    val terminalId: String?, val acquirerId: String?, val paymentAppProviderId: String?, val walletAccountId: String?
)

data class StoredMerchant(
    val merchantId: String, val merchantType: String,   // "PERSONAL" / "BUSINESS"
    val merchantName: String, val emailAddress: String, val phoneNumber: String,
    val addressLine1: String, val addressLine2: String, val city: String, val state: String,
    val countryCode: String, val bvn: String?, val cacNumber: String?,
    val accountNumber: String, val institutionCode: String,
    val acquirerId: String,                 // backend-assigned (resolved from your payment app provider)
    val merchantCategoryCode: String,       // backend-assigned
    val terminalId: String,                 // backend-assigned
    val merchantStatus: String?,            // last known ("ACTIVE", …)
    val currencyCode: String?,
    val walletAccountId: String?            // as stored by the gateway, if supplied
)

data class TapRequest(
    val amountMinorUnits: Long,             // minor units
    val currency: String = "566",           // ISO 4217 numeric, 3 or 4 digits
    val merchantOrderId: String             // your order id — required, non-blank
)

sealed class TapEvent {                     // tap.start's events, in order; Result is the one final event
    data object CardDetected; data object CardContactLost; data object UnsupportedCard
    data object CardReadingComplete; data object SendingRequestOnline; data object ReceivingOnlineResponse
    data class Result(val result: TapResult)
}

data class TapResult(                       // the tap's outcome (TapEvent.Result)
    val responseStatus: String,             // APPROVED / ACCEPTED / DECLINED / FAILED / PENDING / RETRY / NOT_SENT — never null; branch on this
    val responseStatusReason: String?,      // why (e.g. INSUFFICIENT_FUNDS, NO_NETWORK_CONNECTION) — branch on this second
    val responseCode: String?,              // the payment's response code; null on NOT_SENT — receipts/support only
    val message: String?,
    val amountMinorUnits: Long?,
    val cardScheme: String?,                // "VISA", "MASTERCARD", …
    val maskedTokenLast4: String?,
    val merchantTransactionReference: String?,  // SDK-MINTED reference — receipt/status lookup key
    val transactionId: String?, val merchantStatus: String?,
    val creditTransactionId: String?,           // merchant-bank credit id (approved + supported only)
    val isCreditConfirmationSupported: Boolean?, // true ⇒ the SDK will poll and fire softpos.observeCreditConfirmation
    val originalPayment: OriginalPayment?       // on DUPLICATE_MERCHANT_ORDER_ID only — see below
)

data class OriginalPayment(                 // the attempt that decides the order (see "The merchant order ID")
    val responseCode: String?,
    val responseStatus: String?,            // "APPROVED" (already paid) / "ACCEPTED" (debited, waiting for approval) / "PENDING" (still being confirmed)
    val responseStatusReason: String?,
    val amountMinorUnits: Long?,
    val merchantTransactionReference: String?, val transactionId: String?
)

data class MerchantTransaction(             // history row
    val merchantTransactionReference: String,
    val merchantOrderId: String?,           // your own order id as supplied on the charge; groups a sale's attempts
    val amountMinorUnits: Long,
    val status: String,                     // APPROVED / ACCEPTED / DECLINED / PENDING / FAILED / RETRY — stated verbatim
    val responseCode: String?,
    val transactionTime: String?,           // "yyyy-MM-dd HH:mm:ss"
    val currencyCode: String?, val transactionId: String?,
    val cardholderName: String?,            // EMV 5F20, e.g. "AFRIGO ****1234"; null on QR-MPM
    val rail: String,                       // "TAP" / "QR_MPM" / "QR_CPM" — use for logic
    val railLabel: String,                  // "Tap" / "QR" / "Scan" — use for display
    val responseStatusReason: String?,      // the stated cause ("INSUFFICIENT_FUNDS"...); display, never parse
    val creditTransactionId: String?,       // merchant-bank credit id; null unless approved + supported
    val isCreditConfirmationSupported: Boolean?, // true ⇒ SDK is polling; show "confirming credit…" until resolved
    val creditConfirmationStatus: String?,  // "RECEIVED" / final "UNABLE_TO_CONFIRM"; null while unconfirmed
    val isQrClaimed: Boolean?               // merchant QR: true = a wallet claimed it; false = claim released; null = none seen
)

data class TransactionResolvedEvent(        // observeTransactionResolved payload (a pending or accepted sale settled, or became accepted)
    val merchantTransactionReference: String,  // match your sale on this
    val responseCode: String?,              // the wire literal, for receipts and support
    val status: String,                     // "APPROVED" / "DECLINED" / "FAILED" / "RETRY"; "ACCEPTED" once before it (not final) — never "PENDING"
    val reason: String?                     // the stated cause ("INSUFFICIENT_FUNDS"...); display, never parse
)

data class CreditConfirmationEvent(         // observeCreditConfirmation payload (settlement news, not an outcome)
    val merchantTransactionReference: String,  // match your sale on this
    val creditTransactionId: String?,
    val status: String,                     // "RECEIVED" (funds landed) / "UNABLE_TO_CONFIRM" (30-day give-up)
    val amountMinorUnits: Long?,            // credited amount as the bank reported it (RECEIVED only)
    val bankReference: String?,             // the merchant bank's own reference (RECEIVED only)
    val creditedAt: String?                 // when the bank posted the credit (RECEIVED only)
)

data class MerchantStatusEvent(             // observeMerchantStatusChanged payload
    val merchantId: String, val status: String,
    val canAcceptPayments: Boolean,         // branch on this, not on status
    val previousStatus: String?
)

data class MerchantReceipt(                 // getReceipt
    val merchantName: String, val merchantAddress: String,
    val transactionType: String,
    val totalAmountMinorUnits: Long,
    val totalAmountFormatted: String,       // "10.00"
    val maskedToken: String,                // "****1234"
    val merchantTransactionReference: String,
    val qrCodeBase64: String,               // ready-made 512×512 receipt-QR PNG
    val transactionHash: String?,
    val cardholderName: String?
)

// The reads answer VeyraLookup<T> (see Shared):
//   refreshTransactionStatus / refreshCreditConfirmation → VeyraLookup<MerchantTransaction>
//   getTransactionStatus → VeyraLookup<List<TransactionStatus>>
//   getCreditConfirmation → VeyraLookup<CreditConfirmation>
//   paymentStatus → VeyraLookup<OrderPaymentStatus>
//   contextStatus → VeyraLookup<PaymentContextStatus>
data class TransactionStatus(               // the gateway's record of one transaction
    val merchantTransactionReference: String, val merchantId: String,
    val amountMinorUnits: Long?,
    val responseCode: String, val responseStatus: String?, val responseStatusReason: String?,
    val merchantStatus: String?, val transactionId: String?,
    val creditTransactionId: String?, val isCreditConfirmationSupported: Boolean?,
    val merchantOrderId: String?
)
data class CreditConfirmation(              // the merchant bank's answer to getCreditConfirmation
    val creditTransactionId: String,
    val status: String,                     // "RECEIVED" / "UNABLE_TO_CONFIRM"
    val amountMinorUnits: Long?,
    val creditedAt: String?, val bankReference: String?, val message: String?
)

data class OrderPaymentStatus(
    val merchantOrderId: String,
    val responseStatus: String,             // the ORDER's: APPROVED / ACCEPTED / PENDING / DECLINED / FAILED / RETRY
    val responseStatusReason: String?,      // the deciding attempt's (UNABLE_TO_LOCATE_RECORD with no attempts)
    val responseCode: String?,              // the deciding attempt's ("25" with no attempts)
    val merchantTransactionReference: String?, val transactionId: String?,
    val amountMinorUnits: Long?,
    val attempts: List<OrderPaymentAttempt>,  // newest first; empty when there are none
    val answeredBy: String                  // "DEVICE" (this phone's final record) or "GATEWAY"
)
data class OrderPaymentAttempt(
    val merchantTransactionReference: String?, val transactionId: String?, val amountMinorUnits: Long?,
    val responseCode: String?, val responseStatus: String?, val responseStatusReason: String?
)

data class PaymentContextQr(                // createPaymentContext
    val txRef: String?, val expiry: String?, val kid: String?,
    val mpmPayload: String?,                // render as the QR; null unless APPROVED
    val responseStatus: String,             // APPROVED / FAILED / PENDING / NOT_SENT
    val responseStatusReason: String?, val message: String?,
    val originalPayment: OriginalPayment?   // on DUPLICATE_MERCHANT_ORDER_ID only
) { val created: Boolean }                  // APPROVED with txRef and mpmPayload
data class PaymentContextStatus(            // contextStatus(txRef).value
    val txRef: String,
    val state: String,                      // PENDING / IN_FLIGHT / APPROVED / DECLINED / EXPIRED — the QR's lifecycle
    val responseCode: String?, val expiry: String?, val transactionHash: String?,
    val responseStatus: String?, val responseStatusReason: String?   // the payment's outcome once settled
) { val isSettled: Boolean; val isApproved: Boolean }

data class CustomerQrInspection(            // inspectCustomerQr
    val qr: ScannedCustomerQr?,             // set when APPROVED
    val responseStatus: String,             // APPROVED, or FAILED / INVALID_REQUEST (not a payment QR)
    val responseStatusReason: String?, val message: String?
)

data class ScannedCustomerQr(               // pass it back to chargeCustomerQr unchanged
    val amountMinorUnits: Long,             // the QR's own, cryptogram-bound amount
    val cardholderName: String?,            // "AFRIGO ****1234" — display only, outside the cryptogram
) {
    val maskedCard: String                  // "•••• 1234"
    val currencyCode: String                // ISO 4217 numeric, three digits, e.g. "566"
}
data class CustomerQrChargeOutcome(         // chargeCustomerQr — always returned
    val approved: Boolean,                  // responseStatus == APPROVED
    val responseStatus: String,             // never null — branch on this
    val responseStatusReason: String?, val responseCode: String?, val message: String?,
    val transactionId: String?, val merchantTransactionReference: String?, val merchantOrderId: String?,
    val creditTransactionId: String?, val isCreditConfirmationSupported: Boolean?,
    val originalPayment: OriginalPayment?   // on DUPLICATE_MERCHANT_ORDER_ID only
)
```

`CurrencyUtils` (SoftPOS): `getSymbol`, `formatAmount`, `parseDisplayAmountToMinorUnits("325.98") // → 32598L` — use it to convert keyed amounts safely.

---

## Complete flows

### Add a token (wallet)

```
User enters account number
        │
        ▼
  getBanks(accountNumber)  ──►  user picks their bank (institutionCode)
        │
        ▼
verifyAccount
        │
        ├─ not APPROVED ──► show error (flow ends)
        │
        ▼ APPROVED
digitise  (your clientRequestId; Cancel until sent: cancelDigitise(id)
        │                 → NOT_SENT / CANCELLED → leave)
        ├────────────────┬──────────────────────────┐
        ▼                ▼                          ▼
    APPROVED     APPROVE_REQUIRE_AUTH           DECLINED
        │                │                          │
        ▼                ▼                          ▼
  Card added ✓   Show activation methods       Show error
   (flow ends)    (branch on medium)            (flow ends)
                         │
        ┌────────────────┴───────────────────────┐
        ▼                                        ▼
 MASKED_EMAIL /                      CALL_CENTER_PHONE / WEBSITE /
 MASKED_MOBILE_PHONE                 MOBILE_APPLICATION
        │                                        │
        ▼                                        ▼
 requestActivationCode                Show contact info + action button
        │                             ("Call now" / "Open website" / "Open app")
        ▼                                        │
 OTP entry screen                                ▼
 (masked contact +                       observeActivation
  countdown from                    polls every 10 s, up to 5 min
  expirationDateTime)                            │
        │                          ┌─────────────┴───────────┐
        ▼                          ▼                         ▼
    activate                  onActivated                onTimeout
        │                  → wallet home ✓         → "still pending" hint;
        ├─ SUCCESS ──► card active ✓                 SDK keeps checking
        └─ else ────► wrong code — retry
```

### Get paid (merchant) — pick the rail per sale

```
Merchant registered & ACTIVE? ──no──► register / activate first
        │ yes
        ▼
 Amount entry (minor units)
        │
        ├─────────────── Tap ───────────────► tap.start
        │                                       ├─ Cancel (until sent): cancelPayment(orderId)
        │                                       │    → NOT_SENT / CANCELLED → back to amount entry
        │                                       ├─ CardDetected: "hold steady"
        │                                       ├─ UnsupportedCard / CardContactLost:
        │                                       │    transient hint, stays armed
        │                                       └─ Result → result screen
        │
        ├─────────── Show a QR ─────────────► createPaymentContext
        │                                       render mpmPayload; watch the stored row
        │                                       until claimed / final / expired
        │                                       (onExpired blanks the code)
        │
        └────── Scan the customer's QR ─────► inspectCustomerQr → confirm the QR's own amount
                                                → chargeCustomerQr → branch on responseStatus
        Any rail → ACCEPTED (09): customer debited, credit queued — not final.
        Show "payment accepted", hold the goods, no receipt; the SDK keeps
        checking → APPROVED, or FAILED / CREDIT_FAILED (debit reversed)
        After any settled rail:
        getReceipt → show receipt + receipt QR
        (customer scans it with their wallet's processReceipt)
        Lost the result (PENDING, app restarted)?
        paymentStatus(merchantOrderId) → APPROVED: paid · PENDING: wait ·
        ACCEPTED: debited, wait for APPROVED before releasing goods ·
        DECLINED / FAILED / RETRY: pay again with the same order ID
```

### Pay by scanning a merchant QR (wallet)

```
Camera scan ──► inspectScannedQr
                    ├─ rejected (malformed / bad signature / expired) ──► end flow, show reason
                    └─ verified ──► confirm screen (merchant + the QR's amount)
                                        │ user confirms
                                        ▼
                              payScannedContext  (the SDK raises the biometric sheet itself)
                                        │   Cancel while paying ──► cancelPayment(merchantOrderId)
                                        │     CANCELLED → NOT_SENT / CANCELLED → leave
                                        │     too late  → "can no longer be cancelled", keep waiting
                                        ├─ APPROVED ──► success screen; history row APPROVED
                                        ├─ DECLINED / FAILED ──► refused screen; history row says why
                                        ├─ ACCEPTED ──► "payment accepted — waiting for credit approval"; never pay
                                        │               again; history row turns APPROVED, or FAILED / CREDIT_FAILED
                                        ├─ PENDING ──► "still processing" — never pay again; the SDK resolves it
                                        └─ NOT_SENT (AUTH_CANCELLED, ONLINE_REQUIRED, NO_NETWORK_CONNECTION…)
                                           or RETRY (reached Veyra, not sent to the bank)
                                                 ──► show the reason, stay on confirm; paying again pays this QR
```

## Building with React Native?

Use the official React Native SDK —
[`veyra-sdk-react-native`](https://www.npmjs.com/package/veyra-sdk-react-native) — and
its [sample app](https://github.com/Iventure-Tech/veyra-react-native-sample-app), whose
`DEVELOPER-GUIDE.md` is the canonical React Native guide. Do **not** integrate the
artifacts documented here directly from React Native: the SDK's automatic payment-mode
arming follows native screen lifecycle, which a React Native app's JavaScript
navigation does not exercise — the React Native SDK's session hooks exist precisely to
bridge that gap.
