using System;
using System.Drawing;
using System.IO;
using System.IO.Ports;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Forms;

namespace RedmiGamepadServer
{
    internal sealed class ServerForm : Form
    {
        private readonly InputBackend _input = new InputBackend();
        private readonly TextBox _pin = new TextBox();
        private readonly NumericUpDown _port = new NumericUpDown();
        private readonly ComboBox _comPorts = new ComboBox();
        private readonly Label _addresses = new Label();
        private readonly Label _state = new Label();
        private readonly Label _driver = new Label();
        private readonly ListBox _log = new ListBox();
        private TcpListener _listener;
        private CancellationTokenSource _networkStop;
        private SerialPort _serialPort;

        private string CurrentPin
        {
            get
            {
                if (InvokeRequired) return (string)Invoke(new Func<string>(() => _pin.Text.Trim()));
                return _pin.Text.Trim();
            }
        }

        public ServerForm()
        {
            Text = "Redmi Gamepad Server";
            MinimumSize = new Size(690, 520);
            Size = new Size(780, 620);
            StartPosition = FormStartPosition.CenterScreen;
            BackColor = Color.FromArgb(13, 18, 27);
            ForeColor = Color.FromArgb(230, 238, 249);
            Font = new Font("Segoe UI", 9F);
            BuildUi();

            _pin.Text = new Random().Next(100000, 999999).ToString();
            _port.Value = 26760;
            RefreshAddresses();
            RefreshComPorts();

            string driverMessage;
            bool ready = _input.StartVirtualGamepad(out driverMessage);
            _driver.Text = ready ? driverMessage : driverMessage + "  Keyboard/mouse still work.";
            _driver.ForeColor = ready ? Color.FromArgb(75, 218, 164) : Color.FromArgb(255, 186, 104);
            Log(ready ? "Virtual gamepad started." : driverMessage);
            Log("Enter this pairing code in the Android app: " + _pin.Text);
        }

        private void BuildUi()
        {
            var root = new TableLayoutPanel
            {
                Dock = DockStyle.Fill, ColumnCount = 1, RowCount = 5,
                Padding = new Padding(18), BackColor = BackColor
            };
            root.RowStyles.Add(new RowStyle(SizeType.Absolute, 70));
            root.RowStyles.Add(new RowStyle(SizeType.Absolute, 104));
            root.RowStyles.Add(new RowStyle(SizeType.Absolute, 112));
            root.RowStyles.Add(new RowStyle(SizeType.Absolute, 70));
            root.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            Controls.Add(root);

            var header = new Panel { Dock = DockStyle.Fill, BackColor = Color.FromArgb(19, 29, 43) };
            header.Controls.Add(new Label
            {
                Text = "REDMI  GAMEPAD", Font = new Font("Segoe UI Semibold", 18F, FontStyle.Bold),
                ForeColor = Color.White, AutoSize = true, Location = new Point(16, 9)
            });
            header.Controls.Add(new Label
            {
                Text = "WINDOWS COMPANION SERVER  •  .NET FRAMEWORK 4.8",
                ForeColor = Color.FromArgb(139, 159, 185), AutoSize = true, Location = new Point(18, 43)
            });
            root.Controls.Add(header, 0, 0);

            var network = Card("NETWORK / USB TETHERING");
            network.Controls.Add(new Label { Text = "PC addresses:", ForeColor = Muted, Location = new Point(14, 17), AutoSize = true });
            _addresses.Location = new Point(112, 17);
            _addresses.Size = new Size(555, 24);
            _addresses.ForeColor = Color.FromArgb(125, 181, 255);
            network.Controls.Add(_addresses);
            network.Controls.Add(new Label { Text = "Port", ForeColor = Muted, Location = new Point(14, 58), AutoSize = true });
            _port.Location = new Point(55, 54);
            _port.Size = new Size(88, 26);
            _port.Maximum = 65535;
            _port.Minimum = 1;
            network.Controls.Add(_port);
            var start = Button("START NETWORK", Color.FromArgb(55, 117, 215));
            start.Location = new Point(158, 51);
            start.Click += (s, e) => StartNetwork();
            network.Controls.Add(start);
            var stop = Button("STOP", Color.FromArgb(78, 48, 61));
            stop.Location = new Point(282, 51);
            stop.Click += (s, e) => StopNetwork();
            network.Controls.Add(stop);
            var refresh = Button("REFRESH IP", Color.FromArgb(37, 53, 75));
            refresh.Location = new Point(371, 51);
            refresh.Click += (s, e) => RefreshAddresses();
            network.Controls.Add(refresh);
            root.Controls.Add(network, 0, 1);

            var bluetooth = Card("BLUETOOTH CLASSIC – SERIAL PORT PROFILE (SPP)");
            bluetooth.Controls.Add(new Label { Text = "Incoming COM port:", ForeColor = Muted, Location = new Point(14, 24), AutoSize = true });
            _comPorts.DropDownStyle = ComboBoxStyle.DropDownList;
            _comPorts.Location = new Point(145, 19);
            _comPorts.Size = new Size(100, 28);
            bluetooth.Controls.Add(_comPorts);
            var btRefresh = Button("REFRESH", Color.FromArgb(37, 53, 75));
            btRefresh.Location = new Point(255, 18);
            btRefresh.Click += (s, e) => RefreshComPorts();
            bluetooth.Controls.Add(btRefresh);
            var btStart = Button("OPEN BT PORT", Color.FromArgb(55, 117, 215));
            btStart.Location = new Point(345, 18);
            btStart.Click += (s, e) => StartBluetooth();
            bluetooth.Controls.Add(btStart);
            var btStop = Button("CLOSE BT", Color.FromArgb(78, 48, 61));
            btStop.Location = new Point(480, 18);
            btStop.Click += (s, e) => StopBluetooth();
            bluetooth.Controls.Add(btStop);
            bluetooth.Controls.Add(new Label
            {
                Text = "Pair the phone, then create an Incoming COM port in Windows Bluetooth settings.",
                ForeColor = Muted, Location = new Point(14, 61), AutoSize = true
            });
            root.Controls.Add(bluetooth, 0, 2);

            var status = Card("STATUS / PAIRING");
            status.Controls.Add(new Label { Text = "Pair code:", ForeColor = Muted, Location = new Point(14, 18), AutoSize = true });
            _pin.Location = new Point(88, 14);
            _pin.Size = new Size(110, 27);
            _pin.MaxLength = 8;
            _pin.BackColor = Color.FromArgb(9, 14, 22);
            _pin.ForeColor = Color.White;
            _pin.BorderStyle = BorderStyle.FixedSingle;
            status.Controls.Add(_pin);
            status.Controls.Add(new Label { Text = "Connection:", ForeColor = Muted, Location = new Point(221, 18), AutoSize = true });
            _state.Text = "Waiting for phone…";
            _state.Location = new Point(300, 18);
            _state.Size = new Size(350, 25);
            _state.ForeColor = Color.FromArgb(75, 218, 164);
            status.Controls.Add(_state);
            root.Controls.Add(status, 0, 3);

            var logPanel = Card("VIRTUAL DEVICE / EVENT LOG");
            _driver.Location = new Point(14, 34);
            _driver.Size = new Size(670, 34);
            _driver.ForeColor = Color.FromArgb(255, 186, 104);
            logPanel.Controls.Add(_driver);
            _log.Location = new Point(14, 72);
            _log.Size = new Size(670, 122);
            _log.Anchor = AnchorStyles.Top | AnchorStyles.Bottom | AnchorStyles.Left | AnchorStyles.Right;
            _log.BackColor = Color.FromArgb(8, 12, 18);
            _log.ForeColor = Color.FromArgb(186, 202, 222);
            _log.BorderStyle = BorderStyle.FixedSingle;
            logPanel.Controls.Add(_log);
            root.Controls.Add(logPanel, 0, 4);
        }

        private static readonly Color Muted = Color.FromArgb(145, 162, 187);

        private Panel Card(string heading)
        {
            var panel = new Panel { Dock = DockStyle.Fill, BackColor = Color.FromArgb(19, 28, 41), Margin = new Padding(0, 5, 0, 5) };
            panel.Controls.Add(new Label
            {
                Text = heading, ForeColor = Color.FromArgb(125, 166, 221),
                Font = new Font("Segoe UI Semibold", 8F, FontStyle.Bold),
                Location = new Point(14, 5), AutoSize = true
            });
            return panel;
        }

        private Button Button(string text, Color color)
        {
            return new Button
            {
                Text = text, Size = new Size(116, 32), FlatStyle = FlatStyle.Flat,
                BackColor = color, ForeColor = Color.White,
                Font = new Font("Segoe UI Semibold", 8F, FontStyle.Bold), Cursor = Cursors.Hand
            };
        }

        private void RefreshAddresses()
        {
            try
            {
                var list = NetworkInterface.GetAllNetworkInterfaces()
                    .Where(n => n.OperationalStatus == OperationalStatus.Up)
                    .SelectMany(n => n.GetIPProperties().UnicastAddresses)
                    .Where(a => a.Address.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(a.Address))
                    .Select(a => a.Address.ToString()).Distinct().ToArray();
                _addresses.Text = list.Length == 0 ? "No active IPv4 address" : string.Join("   •   ", list);
            }
            catch (Exception ex) { _addresses.Text = ex.Message; }
        }

        private void RefreshComPorts()
        {
            string selected = _comPorts.SelectedItem as string;
            _comPorts.Items.Clear();
            foreach (var port in SerialPort.GetPortNames().OrderBy(p => p)) _comPorts.Items.Add(port);
            if (selected != null && _comPorts.Items.Contains(selected)) _comPorts.SelectedItem = selected;
            else if (_comPorts.Items.Count > 0) _comPorts.SelectedIndex = 0;
        }

        private void StartNetwork()
        {
            if (_listener != null) return;
            try
            {
                _listener = new TcpListener(IPAddress.Any, (int)_port.Value);
                _listener.Start();
                _networkStop = new CancellationTokenSource();
                var listener = _listener;
                var token = _networkStop.Token;
                Task.Run(() => AcceptLoop(listener, token));
                SetState("Network listening on port " + _port.Value);
                Log("Network listener started on TCP " + _port.Value + ".");
            }
            catch (Exception ex)
            {
                StopNetwork();
                Log("Network start failed: " + ex.Message);
                MessageBox.Show(this, ex.Message, "Could not start network listener", MessageBoxButtons.OK, MessageBoxIcon.Error);
            }
        }

        private void AcceptLoop(TcpListener listener, CancellationToken token)
        {
            while (!token.IsCancellationRequested)
            {
                try
                {
                    TcpClient client = listener.AcceptTcpClient();
                    client.NoDelay = true;
                    Task.Run(() =>
                    {
                        using (client) ProcessStream(client.GetStream(), "Network " + client.Client.RemoteEndPoint);
                    });
                }
                catch (SocketException)
                {
                    if (!token.IsCancellationRequested) Log("Network listener stopped unexpectedly.");
                    break;
                }
                catch (ObjectDisposedException) { break; }
            }
        }

        private void StopNetwork()
        {
            try { _networkStop?.Cancel(); } catch { }
            try { _listener?.Stop(); } catch { }
            _listener = null;
            _networkStop = null;
            SetState("Network stopped");
            Log("Network listener stopped.");
        }

        private void StartBluetooth()
        {
            if (_serialPort != null && _serialPort.IsOpen) return;
            if (_comPorts.SelectedItem == null)
            {
                MessageBox.Show(this, "Choose an Incoming Bluetooth COM port first.", "Bluetooth SPP", MessageBoxButtons.OK, MessageBoxIcon.Information);
                return;
            }
            try
            {
                _serialPort = new SerialPort(_comPorts.SelectedItem.ToString(), 115200, Parity.None, 8, StopBits.One)
                {
                    NewLine = "\n", ReadTimeout = 500, WriteTimeout = 1000,
                    DtrEnable = false, RtsEnable = false
                };
                _serialPort.Open();
                var port = _serialPort;
                SetState("Bluetooth COM port open: " + port.PortName);
                Log("Bluetooth SPP receiver opened on " + port.PortName + ".");
                Task.Run(() =>
                {
                    try { ProcessStream(port.BaseStream, "Bluetooth SPP " + port.PortName); }
                    catch (Exception ex) { Log("Bluetooth stream ended: " + ex.Message); }
                });
            }
            catch (Exception ex)
            {
                try { _serialPort?.Close(); } catch { }
                _serialPort = null;
                Log("Bluetooth port failed: " + ex.Message);
                MessageBox.Show(this, ex.Message, "Could not open Bluetooth COM port", MessageBoxButtons.OK, MessageBoxIcon.Error);
            }
        }

        private void StopBluetooth()
        {
            try { _serialPort?.Close(); } catch { }
            _serialPort = null;
            SetState("Bluetooth stopped");
            Log("Bluetooth SPP listener closed.");
        }

        private void ProcessStream(Stream stream, string source)
        {
            try
            {
                using (var reader = new StreamReader(stream, Encoding.UTF8, false, 4096, true))
                using (var writer = new StreamWriter(stream, new UTF8Encoding(false), 1024, true) { AutoFlush = true })
                {
                    string auth = reader.ReadLine();
                    if (auth == null || !auth.StartsWith("AUTH|", StringComparison.Ordinal) ||
                        auth.Substring(5).Trim() != CurrentPin)
                    {
                        writer.WriteLine("ERR|Wrong pairing code. Check the Windows server window.");
                        Log("Rejected connection with invalid pairing code: " + source);
                        return;
                    }

                    writer.WriteLine("OK|Paired");
                    SetState("Connected: " + source);
                    Log("Phone authenticated: " + source);

                    string line;
                    while ((line = reader.ReadLine()) != null)
                    {
                        if (line.Length <= 160) ProcessPacket(line);
                    }
                }
            }
            catch (Exception ex) { Log(source + " disconnected: " + ex.Message); }
            finally
            {
                _input.ReleaseAll();
                SetState("Waiting for phone…");
            }
        }

        private void ProcessPacket(string line)
        {
            try
            {
                string[] p = line.Split('|');
                if (p.Length == 0) return;
                switch (p[0])
                {
                    case "P":
                        if (p.Length < 9) return;
                        _input.ApplyPad(Parse(p[1]), Parse(p[2]), Parse(p[3]), Parse(p[4]),
                            Parse(p[5]), Parse(p[6]), Parse(p[7]), Parse(p[8]));
                        break;
                    case "W":
                        if (p.Length >= 2) _input.ApplyWheel(Parse(p[1]));
                        break;
                    case "K":
                        if (p.Length >= 3) _input.SendKey(Parse(p[1]), Parse(p[2]) != 0);
                        break;
                    case "M":
                        if (p.Length >= 5) _input.SendMouse(Parse(p[1]), Parse(p[2]), Parse(p[3]), Parse(p[4]));
                        break;
                }
            }
            catch (Exception ex) { Log("Input packet error: " + ex.Message); }
        }

        private static int Parse(string value)
        {
            int result;
            return int.TryParse(value, out result) ? result : 0;
        }

        private void SetState(string value)
        {
            if (IsDisposed) return;
            if (InvokeRequired) { BeginInvoke(new Action<string>(SetState), value); return; }
            _state.Text = value;
        }

        private void Log(string value)
        {
            if (IsDisposed) return;
            if (InvokeRequired) { BeginInvoke(new Action<string>(Log), value); return; }
            _log.Items.Add(DateTime.Now.ToString("HH:mm:ss") + "  " + value);
            while (_log.Items.Count > 200) _log.Items.RemoveAt(0);
            _log.TopIndex = Math.Max(0, _log.Items.Count - 1);
        }

        protected override void OnFormClosing(FormClosingEventArgs e)
        {
            StopNetwork();
            StopBluetooth();
            _input.Dispose();
            base.OnFormClosing(e);
        }
    }
}