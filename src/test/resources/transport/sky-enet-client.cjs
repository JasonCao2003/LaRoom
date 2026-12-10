const assert = require('node:assert/strict');
const { Client } = require(process.argv[2]);
const port = Number(process.argv[3]);
const client = new Client({ ip: '127.0.0.1', port, channelLimit: 2, checksum: true });
const payloads = [Buffer.alloc(1929, 1), Buffer.alloc(3, 2)];
const received = new Set();

function fail(error) {
  console.error(error);
  process.exit(1);
}

const timeout = setTimeout(() => fail(new Error('SkyENet probe timed out')), 10000);
client.on('error', fail);
client.on('receive', ({ channelID, data }) => {
  try {
    assert.deepEqual(data, payloads[channelID]);
    received.add(channelID);
    if (received.size === payloads.length) {
      client.disconnect(17);
      clearTimeout(timeout);
      // Let the SkyENet background loop send the disconnect before exiting.
      setTimeout(() => process.exit(0), 600);
    }
  } catch (error) {
    fail(error);
  }
});

client.once('connect', () => {
  try {
    payloads.forEach((payload, channel) => assert.equal(client.send(channel, payload, channel === 0), 0));
  } catch (error) {
    fail(error);
  }
});
client.connect().catch(fail);
