using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using Nefarius.ViGEm.Client;
using Nefarius.ViGEm.Client.Targets;
using Nefarius.ViGEm.Client.Targets.Xbox360;

namespace RedmiGamepadServer
{
    internal sealed class InputBackend : IDisposable
    {
        private readonly object _gate = new object();
        private ViGEmClient _client;
        private IXbox360Controller _pad;
        private readonly HashSet<int> _downKeys = new HashSet<int>();
        private int _buttons;
        private int _hat = 8;
        private int _lx = 128, _ly = 128, _rx = 128, _ry = 128;
        private int _padLx = 128, _padLy = 128, _wheelX = 128;
        private bool _wheelActive;
        private int _lt, _rt, _mouseButtons;

        public bool StartVirtualGamepad(out string message)
        {
            lock (_gate)
            {
                try
                {
                    _client = new ViGEmClient();
                    _pad = _client.CreateXbox360Controller();
                    _pad.Connect();
                    _pad.AutoSubmitReport = false;
                    WritePadLocked();
                    message = "Virtual Xbox 360 controller ready.";
                    return true;
                }
                catch (Exception ex)
                {
                    message = "Gamepad driver unavailable: " + ex.Message;
                    try { _pad?.Disconnect(); } catch { }
                    try { _client?.Dispose(); } catch { }
                    _pad = null;
                    _client = null;
                    return false;
                }
            }
        }

        public void ApplyPad(int buttons, int hat, int lx, int ly, int rx, int ry, int lt, int rt)
        {
            lock (_gate)
            {
                _buttons = buttons;
                _hat = hat;
                _padLx = Clamp(lx, 0, 255);
                _padLy = Clamp(ly, 0, 255);
                _lx = _wheelActive ? _wheelX : _padLx;
                _ly = _padLy;
                _rx = Clamp(rx, 0, 255);
                _ry = Clamp(ry, 0, 255);
                _lt = Clamp(lt, 0, 255);
                _rt = Clamp(rt, 0, 255);
                WritePadLocked();
            }
        }

        public void ApplyWheel(int steering)
        {
            lock (_gate)
            {
                _wheelActive = true;
                _wheelX = Clamp(steering, 0, 255);
                _lx = _wheelX;
                WritePadLocked();
            }
        }

        public void DisableWheel()
        {
            lock (_gate)
            {
                _wheelActive = false;
                _lx = _padLx;
                WritePadLocked();
            }
        }

        private void WritePadLocked()
        {
            if (_pad == null) return;
            try
            {
                _pad.ResetReport();
                _pad.SetButtonState(Xbox360Button.A, (_buttons & 1) != 0);
                _pad.SetButtonState(Xbox360Button.B, (_buttons & 2) != 0);
                _pad.SetButtonState(Xbox360Button.X, (_buttons & 4) != 0);
                _pad.SetButtonState(Xbox360Button.Y, (_buttons & 8) != 0);
                _pad.SetButtonState(Xbox360Button.LeftShoulder, (_buttons & 16) != 0);
                _pad.SetButtonState(Xbox360Button.RightShoulder, (_buttons & 32) != 0);
                _pad.SetButtonState(Xbox360Button.Back, (_buttons & 64) != 0);
                _pad.SetButtonState(Xbox360Button.Start, (_buttons & 128) != 0);
                _pad.SetButtonState(Xbox360Button.LeftThumb, (_buttons & 256) != 0);
                _pad.SetButtonState(Xbox360Button.RightThumb, (_buttons & 512) != 0);
                _pad.SetButtonState(Xbox360Button.Up, _hat == 0 || _hat == 1 || _hat == 7);
                _pad.SetButtonState(Xbox360Button.Right, _hat == 1 || _hat == 2 || _hat == 3);
                _pad.SetButtonState(Xbox360Button.Down, _hat == 3 || _hat == 4 || _hat == 5);
                _pad.SetButtonState(Xbox360Button.Left, _hat == 5 || _hat == 6 || _hat == 7);
                _pad.SetAxisValue(Xbox360Axis.LeftThumbX, ToAxis(_lx));
                _pad.SetAxisValue(Xbox360Axis.LeftThumbY, ToAxis(255 - _ly));
                _pad.SetAxisValue(Xbox360Axis.RightThumbX, ToAxis(_rx));
                _pad.SetAxisValue(Xbox360Axis.RightThumbY, ToAxis(255 - _ry));
                _pad.SetSliderValue(Xbox360Slider.LeftTrigger, (byte)_lt);
                _pad.SetSliderValue(Xbox360Slider.RightTrigger, (byte)_rt);
                _pad.SubmitReport();
            }
            catch
            {
                // A driver reset must not terminate the receiver or block keyboard/mouse fallback.
            }
        }

        private static short ToAxis(int value)
        {
            return (short)((Clamp(value, 0, 255) - 128) * 256);
        }

        public void SendKey(int virtualKey, bool down)
        {
            if (virtualKey <= 0 || virtualKey > 255) return;
            lock (_gate)
            {
                if (down)
                {
                    if (_downKeys.Add(virtualKey)) SendKeyboard((ushort)virtualKey, false);
                }
                else if (_downKeys.Remove(virtualKey))
                {
                    SendKeyboard((ushort)virtualKey, true);
                }
            }
        }

        public void SendMouse(int buttons, int dx, int dy, int wheel)
        {
            lock (_gate)
            {
                var events = new List<INPUT>();
                if (dx != 0 || dy != 0) events.Add(MouseInput(dx, dy, 0, MOUSEEVENTF_MOVE));
                AddMouseButtonEvents(events, buttons);
                _mouseButtons = buttons & 7;
                if (wheel != 0) events.Add(MouseInput(0, 0, unchecked((uint)(wheel * 120)), MOUSEEVENTF_WHEEL));
                if (events.Count > 0) Send(events.ToArray());
            }
        }

        private void AddMouseButtonEvents(List<INPUT> events, int newButtons)
        {
            AddButton(events, _mouseButtons, newButtons, 1, MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP);
            AddButton(events, _mouseButtons, newButtons, 2, MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP);
            AddButton(events, _mouseButtons, newButtons, 4, MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP);
        }

        private static void AddButton(List<INPUT> events, int oldState, int newState, int bit, uint downFlag, uint upFlag)
        {
            bool wasDown = (oldState & bit) != 0;
            bool isDown = (newState & bit) != 0;
            if (wasDown != isDown) events.Add(MouseInput(0, 0, 0, isDown ? downFlag : upFlag));
        }

        private static void SendKeyboard(ushort virtualKey, bool keyUp)
        {
            var input = new INPUT
            {
                type = INPUT_KEYBOARD,
                U = new INPUTUNION
                {
                    ki = new KEYBDINPUT
                    {
                        wVk = virtualKey,
                        wScan = 0,
                        dwFlags = keyUp ? KEYEVENTF_KEYUP : 0,
                        time = 0,
                        dwExtraInfo = UIntPtr.Zero
                    }
                }
            };
            Send(new[] { input });
        }

        private static INPUT MouseInput(int dx, int dy, uint data, uint flags)
        {
            return new INPUT
            {
                type = INPUT_MOUSE,
                U = new INPUTUNION
                {
                    mi = new MOUSEINPUT
                    {
                        dx = dx, dy = dy, mouseData = data, dwFlags = flags,
                        time = 0, dwExtraInfo = UIntPtr.Zero
                    }
                }
            };
        }

        private static void Send(INPUT[] inputs)
        {
            if (inputs != null && inputs.Length > 0)
                SendInput((uint)inputs.Length, inputs, Marshal.SizeOf(typeof(INPUT)));
        }

        public void ReleaseAll()
        {
            lock (_gate)
            {
                foreach (int key in _downKeys) SendKeyboard((ushort)key, true);
                _downKeys.Clear();

                var mouseUps = new List<INPUT>();
                AddMouseButtonEvents(mouseUps, 0);
                if (mouseUps.Count > 0) Send(mouseUps.ToArray());
                _mouseButtons = 0;

                _buttons = 0;
                _hat = 8;
                _lx = _ly = _rx = _ry = 128;
                _padLx = _padLy = _wheelX = 128;
                _wheelActive = false;
                _lt = _rt = 0;
                WritePadLocked();
            }
        }

        public void Dispose()
        {
            lock (_gate)
            {
                ReleaseAll();
                try { _pad?.Disconnect(); } catch { }
                try { _client?.Dispose(); } catch { }
                _pad = null;
                _client = null;
            }
        }

        private static int Clamp(int value, int min, int max)
        {
            return Math.Max(min, Math.Min(max, value));
        }

        private const uint INPUT_MOUSE = 0;
        private const uint INPUT_KEYBOARD = 1;
        private const uint MOUSEEVENTF_MOVE = 0x0001;
        private const uint MOUSEEVENTF_LEFTDOWN = 0x0002;
        private const uint MOUSEEVENTF_LEFTUP = 0x0004;
        private const uint MOUSEEVENTF_RIGHTDOWN = 0x0008;
        private const uint MOUSEEVENTF_RIGHTUP = 0x0010;
        private const uint MOUSEEVENTF_MIDDLEDOWN = 0x0020;
        private const uint MOUSEEVENTF_MIDDLEUP = 0x0040;
        private const uint MOUSEEVENTF_WHEEL = 0x0800;
        private const uint KEYEVENTF_KEYUP = 0x0002;

        [DllImport("user32.dll", SetLastError = true)]
        private static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);

        [StructLayout(LayoutKind.Sequential)]
        private struct INPUT { public uint type; public INPUTUNION U; }

        [StructLayout(LayoutKind.Explicit)]
        private struct INPUTUNION
        {
            [FieldOffset(0)] public MOUSEINPUT mi;
            [FieldOffset(0)] public KEYBDINPUT ki;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct MOUSEINPUT
        {
            public int dx, dy;
            public uint mouseData, dwFlags, time;
            public UIntPtr dwExtraInfo;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct KEYBDINPUT
        {
            public ushort wVk, wScan;
            public uint dwFlags, time;
            public UIntPtr dwExtraInfo;
        }
    }
}