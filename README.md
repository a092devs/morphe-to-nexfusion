# morphe-to-nexfusion

Automatically convert **Morphe patch repositories** into installable **NexFusion `.nxb` bundles** using GitHub Actions — no local Android SDK, Gradle, or PC setup required.

---

## Features

- **100% Cloud-Built via GitHub Actions:** Clones the Morphe patch repo, converts patches to NexFusion DSL, compiles the Android bundle, and publishes a `.nxb` GitHub Release automatically.
- **Auto-Detection:** Automatically extracts the target app name (`Compatibility`), patch version (`gradle.properties`), and supported target app versions from the upstream Morphe repository.
- **Issue-Driven Workflow:** Open an issue using the built-in **Patch Conversion Request** template, and the workflow auto-titles the issue, builds the bundle, publishes the release, comments with the download link, and closes the issue.
- **Optional OpenAI-Compatible AI Porting:** Bring your own OpenAI-compatible API key (OpenAI, OpenRouter, Groq, NVIDIA NIM, Cloudflare Workers AI, etc.) in GitHub Secrets to automatically port complex bytecode/extension patches and self-heal compile errors.

---

## Quick Start (Fork & Build Your Own Bundles)

### 1. Fork (or Make a Private Copy)

- **Public Fork (easiest):** Click **Fork** at the top-right of this repository (`a092devs/morphe-to-nexfusion`) to create your own copy.
- **Private Repository (for personal use):** GitHub does not allow private forks of public repos directly, so if you want your bundles, issues, and releases to stay **private**:
  1. Create a new **Private** repository on GitHub (e.g., `my-morphe-to-nexfusion`).
  2. Click **Import code** (or push a mirror clone of this repo into your private repo):
     ```bash
     git clone --bare https://github.com/a092devs/morphe-to-nexfusion.git
     cd morphe-to-nexfusion.git
     git push --mirror https://github.com/<your-username>/my-morphe-to-nexfusion.git
     ```

### 2. Enable GitHub Actions & Permissions

1. Open your repository's **Actions** tab and click **I understand my workflows, go ahead and enable them** (if prompted).
2. Go to **Settings → Actions → General → Workflow permissions**.
3. Select **Read and write permissions** and click **Save**.
   > This is required so the workflow can create GitHub Releases, upload `.nxb` files, and update/close conversion issues.

### 3. (Optional) Add AI Credentials (NVIDIA NIM, Cloudflare, OpenCode)

Deterministic patches (simple hooks, composables, early returns) convert **without** any API key.
To also port complex Morphe patches using AI, add one or more of the following provider secrets under **Settings → Secrets and variables → Actions → New repository secret**. The converter automatically falls back across whichever providers you configure:

#### Recommended Providers

| Provider | GitHub Secrets | Notes |
|----------|----------------|-------|
| **NVIDIA NIM** | `NVIDIA_NIM_API_KEY` *(or comma-separated `NVIDIA_NIM_API_KEYS`)*, optional `NVIDIA_NIM_MODEL` | Uses top-tier models (`nvidia/nemotron-3-ultra-550b-a55b`, `qwen/qwen4-35b-a3b`, `minimaxai/minimax-m3.1-flash`). |
| **OpenCode** | `OPENCODE_API_KEY` *(or comma-separated `OPENCODE_API_KEYS`)* | Free/fast Zen models (`deepseek-v4.1-flash-free`, `mimo-v2.6-flash-free`, `big-pickle`). |
| **Cloudflare Workers AI** | `CLOUDFLARE_API_TOKEN` *(or `CLOUDFLARE_API_TOKENS`)* + `CLOUDFLARE_ACCOUNT_ID` | Runs `@cf/openai/gpt-oss-120b`, `@cf/meta/llama-3.3-70b-instruct-fp8-fast`, and `@cf/qwen/qwen2.5-coder-32b-instruct`. |

#### Custom OpenAI-Compatible Provider *(Optional)*

You can also use any custom OpenAI-compatible endpoint (OpenRouter, Groq, self-hosted vLLM/Ollama, etc.):

- `OPENAI_API_KEY` *(or `OPENAI_API_KEYS`)*
- `OPENAI_BASE_URL` *(optional, defaults to `https://api.openai.com/v1`)*
- `OPENAI_MODEL` *(optional, or `OPENAI_MODELS`)*

---

## How to Create a `.nxb` Bundle

### Option A: Using the Issue Template (Recommended)

1. Go to your repository's **Issues** tab and click **New issue**.
2. Select **Patch Conversion Request** (`Get started`).
3. Fill out the form:
   - **Morphe Patch Repository URL** *(required)*: GitHub URL of the Morphe patches repo (e.g., `https://github.com/MorpheApp/morphe-patches`).
   - **Target App Package Name** *(required)*: Android package name (e.g., `com.google.android.apps.youtube.music`).
   - **Target App Name** *(optional)*: Leave blank to auto-detect from the Morphe repo.
   - **Morphe Patch Version** *(optional)*: Leave blank to auto-detect from `gradle.properties`.
   - **Target App Versions** *(optional)*: Leave blank to auto-detect supported versions from the Morphe repo.
   - **App Icon Color (0xRRGGBB)** *(optional)*: Accent color for the app card in NexFusion.
4. **Leave the issue title as-is** (`[Convert] New Patch Request`) and click **Submit new issue**.
5. The workflow will automatically:
   - Check for duplicate requests for the same package name.
   - Rename the issue title dynamically with the detected app name and version.
   - Build the `.nxb` bundle and publish a **GitHub Release**.
   - Comment on the issue with the direct `.nxb` download link and close the issue.

### Option B: Manual Trigger (`workflow_dispatch`)

1. Go to **Actions → Convert Morphe Patches to .nxb Bundle**.
2. Click **Run workflow**, enter the patch repo URL, app name, and package name, and click **Run workflow**.
3. Download the `.nxb` from the **Releases** page (or workflow **Artifacts**).

---

## Installing the Bundle in NexFusion

1. Download the `.nxb` file from the **Releases** page (or the link commented on your issue).
2. Open **NexFusion Manager → Bundles → Import**.
3. Select the downloaded `.nxb` file.
4. Enable your desired patches and patch the target app.

---

## Security & Privacy

- This repository contains **zero hardcoded API keys or credentials**.
- All AI secrets live in your own repository's **GitHub Actions Secrets** (`${{ secrets.* }}`) and are never exposed in logs or bundles.

---

## License

See [LICENSE](LICENSE) for details.
