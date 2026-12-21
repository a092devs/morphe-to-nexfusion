# morphe-to-nexfusion

> [!WARNING]
> **This repository has been archived and is no longer maintained.**
>
> Automated conversion of external Morphe patch repositories into runtime NexFusion `.nxb` bundles is not reliable and is no longer supported.
>
> **Want support for a specific app?** You can submit app requests directly in the **[NexFusion Telegram chat group](https://t.me/nexfusion_chat)**.

---

Convert **Morphe patch repositories** into installable **NexFusion `.nxb` bundles** using GitHub Actions — no PC or Android SDK needed.

👉 **[Request a `.nxb` Bundle (Open Issue)](https://github.com/a092devs/morphe-to-nexfusion/issues/new?template=patch-conversion.yml)**

---

## Request a Bundle (No Setup Needed)

1. Click **[Request a `.nxb` Bundle](https://github.com/a092devs/morphe-to-nexfusion/issues/new?template=patch-conversion.yml)**.
2. Enter the **Morphe Patch Repository URL** *(and **Target App Package Name** if the repo supports multiple apps — single-app repos are auto-detected)*. Leave the title as-is.
3. *(Optional)* To include or skip specific patches, write `Only convert: Patch1, Patch2` or `Skip: Patch3` in **Specific Patches**.
4. Submit the issue. GitHub Actions will build the `.nxb` bundle, publish a **Release**, comment with the download link, and close the issue.

---

## Fork or Make a Private Copy

Want to run your own builds or keep your bundles private?

1. **Fork** this repo *(or mirror-push it into a **Private** repo)*:
   ```bash
   git clone --bare https://github.com/a092devs/morphe-to-nexfusion.git
   cd morphe-to-nexfusion.git
   git push --mirror https://github.com/<your-username>/my-morphe-to-nexfusion.git
   ```
2. Open the **Actions** tab and enable workflows.
3. Go to **Settings → Actions → General → Workflow permissions**, select **Read and write permissions**, and **Save**.
4. *(Optional — for AI-assisted porting in your own fork)* Add any of these under **Settings → Secrets and variables → Actions**:
   - **NVIDIA NIM:** `NVIDIA_NIM_API_KEY`
   - **OpenCode:** `OPENCODE_API_KEY`
   - **Cloudflare Workers AI:** `CLOUDFLARE_API_TOKEN` + `CLOUDFLARE_ACCOUNT_ID`
   - **Custom OpenAI-compatible:** `OPENAI_API_KEY` *(plus optional `OPENAI_BASE_URL` and `OPENAI_MODEL`)*

*(Simple hooks convert even without any AI secrets.)*

---

## Install in NexFusion

1. Download the `.nxb` file from **Releases** (or from the issue comment).
2. Open **NexFusion Manager → Bundles → Import** and select the `.nxb` file.
3. Enable your patches and patch the app.

---

## License

See [LICENSE](LICENSE) for details.
