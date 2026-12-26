const mineflayer = require('../bot/node_modules/mineflayer')
const bot = mineflayer.createBot({ host: '127.0.0.1', port: 25887, username: 'rxdr', version: '1.21.1', auth: 'offline' })
const timeout = setTimeout(() => process.exit(1), 140000)
let sent = false
bot.on('message', message => {
  const line = message.toString()
  console.log(line)
  if (line.includes('SteveProbe') && line.includes('boredom')) {
    console.log('STEVE CHAT PASS')
    clearTimeout(timeout)
    bot.quit()
  }
})
bot.on('playerJoined', player => {
  if (player.username !== 'SteveProbe' || sent) return
  sent = true
  setTimeout(() => bot.chat('Steve, mood'), 7500)
})
bot.on('error', error => { console.error(error); process.exit(1) })
