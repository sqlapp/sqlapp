# Desktop distribution for Windows, macOS and Linux

[Development index](README.md) · [Schema designer](schema-designer-spec.md) · [Swing guide](../../sqlapp-swing/README.md)

Status: stages 1 and 2 implemented; stages 3 and 4 proposed. Updated: 2026-12-28.
Stage 2 was checked on Windows and in a Linux container with a virtual display. The macOS
package has not been built yet.

The maintainer wants the desktop application to be usable outside Windows and has
chosen the name "sqlapp Desktop". macOS is supported on ARM64 only; Intel Macs are not
a target. No Mac is available for manual checks. The other rules on this page are proposals.

## State before stage 1

Checked in the source on 2026-12-28. Nothing was run on macOS or a Linux desktop.

| Area | State |
|---|---|
| `run`, `installDist`, `distZip`, `distTar` | Not limited to Windows, but need Java 25 on the user's computer |
| `desktopRuntime`, `desktopImage`, `desktopZip`, `desktopInstaller`, `verifyDesktopImage` | Windows only: an explicit check, `.exe` tool names, the Windows image layout and Windows installer options |
| Application code | No Windows API use found |
| Native libraries | The five bundled dependencies with native libraries (FlatLaf, SQLite, LZ4, Zstandard and Snappy) contain them for Windows, Linux and macOS on ARM64 |
| Closing on macOS | No quit handler is installed. The unsaved-changes and running-work checks are in the window listener, so Cmd+Q may bypass them |
| Shortcuts | File shortcuts and the report search accept Cmd. Undo, redo, and find, replace and go to line in the editors are bound to Ctrl only |
| Generated Gradle instructions | Direct transfer shows `gradlew.bat` only; file transfer shows both forms |
| Continuous integration | No workflow builds or tests the desktop application |

The limitation is therefore mostly the package with a bundled Java, plus a few macOS
details.

## Packages

| System | Portable | Installer |
|---|---|---|
| Windows x64 | ZIP (existing) | EXE (existing) |
| macOS ARM64 | ZIP with the application bundle | DMG |
| Linux x64 | `tar.gz` | DEB |

- Provide the portable packages first. Installers for macOS and Linux follow.
- Windows and Linux on ARM64 can be built from the same tasks on such a machine, but are
  not offered until they are tested. Add RPM on request.
- `jpackage` does not build packages for another system. Each package is built on its
  own system.
- Keep one set of tasks: `desktopRuntime`, `desktopImage`, `verifyDesktopImage` and
  `desktopInstaller` select the format from the current system. `desktopPortable`
  replaces `desktopZip`, because it also creates `tar.gz`.
- Create the macOS and Linux archives with the system tools `ditto` and `tar`. They keep
  executable files, links and the macOS code signature.
- Isolate the differences between systems in one small description: tool suffix, paths
  inside the image, archive type, installer type and options. Do not repeat system
  checks in every task.
- Unsupported systems get an error that names `installDist` as the alternative.

### Name

- The displayed name is "sqlapp Desktop": window title, menu entry and installer.
- Use `sqlapp-desktop` for the executable and package files, because spaces complicate
  scripts and Linux package names.
- The module and Java packages stay `sqlapp-swing` and `dev.sqlapp.swing`.
- Keep the Windows upgrade UUID, and check that an installation under the old name is
  replaced and not left beside the new one.
- `~/.sqlapp` stays, so drivers and profiles are kept.

### Version on macOS

The project version is 0.96.0. `jpackage` on macOS has rejected versions that start
with zero; whether Java 25 still does was not confirmed. The bundle version therefore
always has one added to its first number: 1.96.0 for 0.96.0 and 2.0.0 for 1.0.0. It only
increases, also when the project reaches 1.0. The file name and the copyright text of the
bundle have the real version. Other systems use the project version.

### Icon

The icon is the database and tables symbol of the logo. `design/logo/GenerateIcons.java`
draws it and writes the window icons and the `ico`, `icns` and `png` package icons, so
that no image editor is needed. Up to 32 pixels it draws a simpler symbol.

### Signing

Unsigned applications are blocked or warned about on macOS and warned about on
Windows. Signing needs paid certificates and, on macOS, notarization. Deliver unsigned
packages first and document how to open them. Keep signing as an optional step whose
credentials come from the build environment and never from the repository.

### Java runtime and licenses

- The runtime is created from the `jmods` folder of the JDK. Some JDK distributions do
  not include it; check for it and report which kind of JDK is needed.
- The Java notices are read from the selected JDK, so they are collected separately on
  each system. Confirm that `legal` and the root notice files are found in the macOS
  JDK layout.
- Confirm that the reviewed third-party inventory is the same on each system.

## Application changes

1. Install a macOS quit handler that uses the same checks as closing the window. Move
   that decision out of the window listener into one method. This comes first, because
   unsaved work can be lost.
2. Accept Cmd as well as Ctrl for editor shortcuts, as the file shortcuts already did.
   Replace uses Cmd+Option+F, because macOS hides the application with Cmd+H.
3. Show both `./gradlew` and `gradlew.bat` in the direct transfer instructions, as the
   file transfer instructions do.
4. Check fonts for Japanese text, high-DPI scaling, file dialogs and drag and drop on
   each system.

## Verification

The workflow `.github/workflows/desktop.yml` runs on Windows, macOS and Linux for
changes to the desktop application or its packaging, and on request:

- the `sqlapp-swing` tests; on Linux with a virtual display where a test needs one;
- the portable package and `verifyDesktopImage`, which runs JDBC, SQLite and user
  interface library checks with the bundled Java;
- `scripts/check_desktop_package.sh`, which extracts the package, starts the application
  and checks that it keeps running;
- upload of the packages as workflow results. Publishing them in a release stays a
  separate, manual decision.

This does not replace starting the application on a real desktop. The compatibility
statement in the README lists only systems on which that was done, with the date.

macOS packages are therefore marked "not verified on a real desktop" in the README and
the release notes. They have only the automated checks of the workflow, which has not
run yet. The macOS quit handling and shortcuts are covered by unit tests of the shared
close decision and key selection. Remove the mark only after a check on a Mac, for example by a user.

## Delivery

| Stage | Contents |
|---|---|
| 1 | Quit handler, shortcuts and instructions; name "sqlapp Desktop" |
| 2 | Portable packages for three systems, verification and workflow |
| 3 | DMG and DEB |
| 4 | Signing, if certificates are available |

Stage 1 does not depend on the Schema designer. Finish it first, so that the designer
uses the shared close and shortcut handling from the start.
