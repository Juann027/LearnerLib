const { createClient } = require('minecraft-protocol');

const port = Number(process.argv[2] ?? '25578');
if (!Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error('Informe a porta do servidor local de teste.');
}

for (const username of ['ObservatoryOne', 'ObservatoryTwo']) {
    const client = createClient({
        host: '127.0.0.1',
        port,
        username,
        auth: 'offline',
        version: '1.21.1',
    });
    client.on('ping', ({ id }) => client.write('pong', { id }));
    client.on('position', ({ teleportId }) => client.write('teleport_confirm', { teleportId }));
    client.on('login', () => console.log(username, 'entrou'));
    client.on('end', reason => console.log(username, 'saiu', reason));
    client.on('error', error => console.error(username, error.message));
}
