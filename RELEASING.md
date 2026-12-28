# Releasing Milau

Pushing a tag such as `v1.0.0` starts the [release workflow](.github/workflows/release.yml). It tests, builds and signs the modules, and uploads them to the [Maven Central Portal](https://central.sonatype.com/), which validates them. Nothing is public until you press **Publish** in the Portal. After that, a release can never be changed or removed.

## One-time setup

### 1. The namespace on Maven Central

Maven Central must know that you own `io.github.kigsmtua`, the namespace of the `kigsmtua` GitHub account.

- [ ] Sign in at https://central.sonatype.com/ and open **Namespaces**. Milau 0.1.0 was published under this namespace in 2018, so the Sonatype account used then may already own it. Try that account first.
- [ ] If you have no such account, choose **Sign in with GitHub** as `kigsmtua`. The Portal normally adds `io.github.kigsmtua` as a verified namespace.
- [ ] If the namespace is there but unverified, choose **Verify Namespace**, copy the verification key, create a public repository with that key as its name under `github.com/kigsmtua`, and confirm. Delete the repository once the namespace is verified.
- [ ] If the Portal says that somebody else owns the namespace, or does not add it, write to central-support@sonatype.com.

### 2. A signing key

Maven Central accepts only signed files, and checks them against the **primary** key. Use a key whose primary key signs, without a signing subkey:

```sh
gpg --quick-generate-key "Your Name <you@example.com>" rsa4096 sign 2y
gpg --list-secret-keys --keyid-format long               # shows the key id
gpg --keyserver keyserver.ubuntu.com --send-keys <key id>
gpg --armor --export-secret-keys <key id>                # the SIGNING_KEY secret
```

- [ ] The public key is on `keyserver.ubuntu.com`. The name and email address in it become public.
- [ ] The secret key and its revocation certificate are backed up outside GitHub.

### 3. The secrets on GitHub

- [ ] In the Portal, generate a user token under **Account**.
- [ ] In the repository, create the environment `maven-central` under **Settings > Environments**. Add yourself as a required reviewer, so that a pushed tag waits for your approval.
- [ ] Add these secrets to that environment:

| Secret | Value |
|---|---|
| `CENTRAL_USERNAME` | The user name of the Portal user token |
| `CENTRAL_PASSWORD` | The password of the Portal user token |
| `SIGNING_KEY` | The ASCII-armoured secret key, including its `BEGIN` and `END` lines |
| `SIGNING_PASSWORD` | The passphrase of that key |

### 4. The docs site

- [ ] Under **Settings > Pages**, set **Source** to **GitHub Actions**. Until then, the [docs workflow](.github/workflows/docs.yml) builds the site but does not deploy it.
- [ ] Run the latest Docs workflow on `master` again, and check https://kigsmtua.github.io/milau/. Then link to it from the README and the repository's description.

## Dry run

This builds the bundle and checks it against Maven Central's requirements, without uploading anything. No Gradle task can upload. CI does the same for every pull request, with a throwaway signing key.

```sh
./gradlew centralBundle -Pversion=1.0.0
```

The bundle is `build/central/milau-1.0.0-bundle.zip`. It is unsigned unless `ORG_GRADLE_PROJECT_signingKey` and `ORG_GRADLE_PROJECT_signingPassword` are set. If you set them, add `--no-configuration-cache`, so that Gradle does not write the key to disk.

## Each release

The examples release 1.0.0.

### Prepare

- [ ] Set `version=1.0.0` in `gradle.properties`.
- [ ] In `CHANGELOG.md`, complete the section of the release and date its heading: `## 1.0.0 - 2026-01-31`.
- [ ] Set the version wherever `README.md` and `docs/` show it; `git grep -n -e -SNAPSHOT README.md docs` finds the places. For 1.0.0, also remove the "Not yet published" note and the `includeBuild` instructions.
- [ ] Do a dry run.
- [ ] Open a pull request, and merge it when CI is green.

### Release

- [ ] Tag the merge commit and push the tag. The workflow refuses a tag that does not match `gradle.properties`, or a changelog without a date.

  ```sh
  git tag -a v1.0.0 -m "Milau 1.0.0" <merge commit>
  git push origin v1.0.0
  ```

- [ ] Approve the Release workflow, and wait until it reports `VALIDATED`.
- [ ] Open the deployment at https://central.sonatype.com/publishing/deployments and check that it has every module.
- [ ] Press **Publish**. This cannot be undone.

### Afterwards

- [ ] Wait until https://repo1.maven.org/maven2/io/github/kigsmtua/milau-core/1.0.0/ exists, and try the release in a small project.
- [ ] Create a GitHub release for the tag, with the changelog section as its notes.
- [ ] Set the next version, such as `version=1.1.0-SNAPSHOT`, in `gradle.properties` and under Versioning in `README.md`, and add an `Unreleased` section to `CHANGELOG.md`.

## When something goes wrong

- **Before you press Publish:** choose **Drop** for the deployment in the Portal. If the fix needs a commit, merge it, delete the tag (`git push --delete origin v1.0.0` and `git tag -d v1.0.0`) and tag the new commit. Otherwise, run the workflow again.
- **After you press Publish:** the version is final. Fix the problem in a new version, such as 1.0.1.
