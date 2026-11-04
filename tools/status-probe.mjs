// MSC 协议验证脚本：对运行中的服务端做一次 handshake + status 握手，打印原始回包。
// 用途是在写 Java 协议层之前，先把 1.21.11 (protocol 774) 的线上格式钉死。
import net from 'node:net';

const HOST = process.argv[2] || '127.0.0.1';
const PORT = Number(process.argv[3] || 25565);
const PROTOCOL = Number(process.argv[4] || 774);

const vi = (n) => {
  const out = [];
  do {
    let b = n & 0x7f;
    n >>>= 7;
    if (n !== 0) b |= 0x80;
    out.push(b);
  } while (n !== 0);
  return Buffer.from(out);
};
const str = (s) => {
  const b = Buffer.from(s, 'utf8');
  return Buffer.concat([vi(b.length), b]);
};
const pkt = (fields) => {
  const body = Buffer.concat(fields);
  return Buffer.concat([vi(body.length), body]);
};

const handshake = pkt([vi(0x00), vi(PROTOCOL), str(HOST), (() => {
  const p = Buffer.alloc(2);
  p.writeUInt16BE(PORT);
  return p;
})(), vi(1)]);
const statusRequest = pkt([vi(0x00)]);

console.log('>> handshake  ', handshake.toString('hex'));
console.log('>> status_req ', statusRequest.toString('hex'));

const socket = net.connect(PORT, HOST);
let buf = Buffer.alloc(0);
let sent = false;

socket.on('connect', () => {
  socket.write(handshake);
  socket.write(statusRequest);
  sent = true;
});

socket.on('data', (chunk) => {
  buf = Buffer.concat([buf, chunk]);
  try {
    const json = decodePacket();
    if (json) {
      console.log('<< raw        ', json.toString('hex'));
      console.log('<< json       ', JSON.stringify(JSON.parse(json.toString('utf8')), null, 2));
      socket.destroy();
      process.exit(0);
    }
  } catch (e) {
    console.error('decode failed:', e.message, buf.toString('hex'));
    process.exit(1);
  }
});

socket.on('error', (e) => {
  console.error('socket error:', e.code || e.message);
  process.exit(1);
});

setTimeout(() => {
  console.error('timeout: 没收到完整回包 (sent=' + sent + ', buffered=' + buf.length + ')');
  process.exit(1);
}, 5000);

function readVarInt() {
  let value = 0, size = 0;
  for (;;) {
    if (size >= buf.length) return null;
    const b = buf[size++];
    value += (b & 0x7f) << (7 * (size - 1));
    if ((b & 0x80) === 0) break;
    if (size > 5) throw new Error('VarInt 超过 5 字节');
  }
  buf = buf.subarray(size);
  return value >>> 0;
}

function decodePacket() {
  const start = buf;
  const len = readVarInt();
  if (len === null) { buf = start; return null; }
  if (buf.length < len) { buf = start; return null; }
  const body = Buffer.from(buf.subarray(0, len));
  buf = Buffer.from(buf.subarray(len));
  const bodyView = { buf: body, off: 0 };
  const id = readIntFrom(bodyView);
  const jsonLen = readIntFrom(bodyView);
  return bodyView.buf.subarray(bodyView.off, bodyView.off + jsonLen);

  function readIntFrom(view) {
    let value = 0, size = 0;
    for (;;) {
      const b = view.buf[view.off++];
      value += (b & 0x7f) << (7 * size);
      size++;
      if ((b & 0x80) === 0) break;
    }
    return value >>> 0;
  }
}
