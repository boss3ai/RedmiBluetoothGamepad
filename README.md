# Redmi Gamepad

Turn an Android phone into a Windows game controller, steering wheel, mouse and keyboard.

**Target devices**
- Phone: Android 9 (API 28) or newer. Designed for the Redmi Note 7.
- PC: Windows 10 with .NET Framework 4.8.
- Build system: GitHub Actions builds the Android APK and Windows companion.

## Important connection note

This project does **not** use Android Bluetooth HID Device mode. Some Android phone firmware does not expose the HID peripheral profile; on those phones, an app cannot make the phone appear to Windows as a native Bluetooth HID gamepad without firmware support.

Instead, the phone sends controller input to the Windows companion:

| Transport | How it works | Windows companion required |
|---|---|---|
| Wi-Fi | TCP over the local network | Yes |
| USB | TCP over Android USB tethering | Yes |
| Bluetooth | Bluetooth Classic Serial Port Profile (SPP/RFCOMM) | Yes |

Bluetooth SPP is not Bluetooth HID. Pair the phone and PC, configure an **Incoming** Bluetooth COM port in Windows, then select that COM port in the server. This is a host-server connection, not a no-software Bluetooth connection.

## Features

- Xbox-inspired on-screen controller: A/B/X/Y, D-pad, LB/RB, LT/RT, Back and Start.
- Dual analog touch sticks.
- PlayStation-inspired button symbols and colors.
- Steering wheel screen with gyroscope steering and center control.
- Mouse touchpad, left/right click and wheel scrolling.
- Keyboard control pad with hold-to-press keys.
- Drag-and-drop positioning for controller controls; layout is saved on the phone.
- Local TCP transport and Bluetooth SPP.
- Pairing-code handshake between phone and PC.
- Keyboard and mouse injection through Windows SendInput.
- Optional virtual Xbox 360 controller through ViGEmBus.

**Gamepad emulation note:** The current Windows backend exposes an Xbox 360/XInput virtual controller. The PlayStation option changes the on-phone appearance only; it does not create a DualShock/DualSense virtual device.

## Repository layout

- app/ — Android controller app.
- WindowsServer/ — Windows Forms companion server targeting .NET Framework 4.8.
- .github/workflows/build.yml — builds both deliverables.

## Download prebuilt files

1. Open the repository's **Actions** tab.
2. Open the latest successful **Build APK and Windows Server** run.
3. Download:
   - **Redmi-Gamepad-APK** — Android debug APK.
   - **Redmi-Gamepad-Windows** — ZIP containing the Windows EXE and required managed libraries.
4. Install the APK on the phone. Android may ask you to allow installation from the browser/file manager.

Every push to main and every manual workflow dispatch starts a new build.

## Windows setup

1. Extract Redmi-Gamepad-Windows.zip.
2. Run RedmiGamepadServer.exe on Windows 10.
3. The server displays a six-digit pairing code and the PC's active IPv4 addresses.
4. Click **START NETWORK**. Allow the app through Windows Defender Firewall on private networks.
5. In the Android app, enter the PC IPv4 address, port 26760, and pairing code. Tap **WI-FI / USB**.
6. Test the virtual controller with joy.cpl (Windows Game Controllers).

### Virtual Xbox controller driver

The optional virtual Xbox 360 output uses the ViGEmBus driver through Nefarius.ViGEm.Client. Install a compatible ViGEmBus driver separately if you need Windows games to see a virtual Xbox controller.

**Maintenance warning:** ViGEmBus is an archived/retired project and no longer receives upstream maintenance. It is not bundled with this repository. Install it only if you accept that maintenance status. If the driver is unavailable, the companion still supports keyboard and mouse mode.

## USB connection

1. Connect the phone to Windows by USB.
2. Enable **USB tethering** in Android network settings.
3. Click **REFRESH IP** in the Windows server.
4. Use the PC-side tethering IPv4 address shown in the server, with port 26760, in the phone app.
5. Click **START NETWORK** on the Windows server and connect from the phone.

USB tethering is a network transport; it does not make the phone a USB HID device.

## Bluetooth SPP setup

1. Pair the phone and Windows PC in Android/Windows Bluetooth settings.
2. In Windows Bluetooth settings, add/configure an **Incoming** Bluetooth COM port for the paired phone. The exact settings UI varies by Windows build and Bluetooth adapter.
3. Open the Windows server and click **REFRESH** in the Bluetooth section.
4. Select the **Incoming** COM port and click **OPEN BT PORT**.
5. In the phone app, enter the server pairing code and tap **BT**; select the paired Windows PC.

If Windows does not provide an Incoming COM port for your Bluetooth adapter, use Wi-Fi or USB tethering instead. Bluetooth SPP support depends on the Windows Bluetooth stack and adapter.

## Build locally

### Android APK

Requirements: JDK 17, Android SDK platform 35, Gradle 8.9.

From the repository root, run:

    gradle --no-daemon assembleDebug

Output: app/build/outputs/apk/debug/app-debug.apk.

### Windows EXE

Requirements: Windows 10, .NET SDK 8 (to build), and .NET Framework 4.8 on the target Windows PC.

From the repository root, run:

    dotnet restore WindowsServer/RedmiGamepadServer.csproj
    dotnet build WindowsServer/RedmiGamepadServer.csproj -c Release --no-restore

Output: WindowsServer/bin/Release/net48/RedmiGamepadServer.exe plus its companion DLLs. Keep the DLLs in the same folder as the EXE.

## Protocol (internal)

UTF-8 newline-delimited records over TCP or SPP:

- AUTH|<pair-code> — authenticate a connection.
- P|buttons|hat|lx|ly|rx|ry|lt|rt — virtual gamepad state.
- W|steering — gyroscope steering axis.
- K|virtual-key|down — keyboard key down/up.
- M|buttons|dx|dy|wheel — mouse movement, buttons and wheel.

The receiver releases held inputs when a connection ends.

## Security and limitations

- Use this only on a trusted local network. The pairing code is a basic connection check, not encrypted transport.
- Do not forward the TCP port to the public internet.
- Wi-Fi and USB tethering need the Windows companion server.
- Bluetooth SPP needs the Windows companion server and an Incoming COM port.
- No HID-mode Bluetooth or USB emulation is provided.
- Gyroscope availability and behavior depend on the phone sensor hardware.
- CI compilation does not prove that every Bluetooth adapter or Windows configuration will work. Test the transport on the actual PC and phone.

## License

MIT. See LICENSE.
