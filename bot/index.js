/**
 * Mineflayer Bot Client Bridge for Laya-Powered Autonomous Minecraft Agent
 * Connects to Minecraft server and links with Python System 1/System 2 WebSocket bridge.
 * Supports modded GUI inspection, custom window slots, timed redstone machines, and skill execution.
 */

const mineflayer = require('mineflayer');
const { pathfinder, Movements, goals } = require('mineflayer-pathfinder');
const WebSocket = require('ws');
const Vec3 = require('vec3').Vec3;

// Configuration
const CONFIG = {
    host: process.env.MC_HOST || '127.0.0.1',
    port: parseInt(process.env.MC_PORT || '25565'),
    username: process.env.MC_USERNAME || 'Steve_Laya',
    version: process.env.MC_VERSION || false, // auto-detect
    bridgeWsUrl: process.env.BRIDGE_WS_URL || 'ws://127.0.0.1:8765',
    telemetryIntervalMs: 100 // 10Hz telemetry
};

console.log(`[Bot] Initializing bot client for ${CONFIG.username} -> ${CONFIG.host}:${CONFIG.port}`);

let bot = null;
let ws = null;
let defaultMovements = null;
let activeWindowData = null;

function connectWebSocket() {
    console.log(`[Bridge] Connecting to Python backend at ${CONFIG.bridgeWsUrl}...`);
    ws = new WebSocket(CONFIG.bridgeWsUrl);

    ws.on('open', () => {
        console.log('[Bridge] Successfully connected to Python decision engine!');
    });

    ws.on('message', async (data) => {
        try {
            const command = JSON.parse(data);
            await handleCommand(command);
        } catch (err) {
            console.error('[Bridge] Error parsing incoming command:', err);
        }
    });

    ws.on('close', () => {
        console.log('[Bridge] Connection closed. Reconnecting in 3s...');
        setTimeout(connectWebSocket, 3000);
    });

    ws.on('error', (err) => {
        console.error('[Bridge] WebSocket error:', err.message);
    });
}

function initBot() {
    bot = mineflayer.createBot({
        host: CONFIG.host,
        port: CONFIG.port,
        username: CONFIG.username,
        version: CONFIG.version
    });

    bot.loadPlugin(pathfinder);

    bot.on('spawn', () => {
        console.log(`[Bot] ${bot.username} spawned in world!`);
        defaultMovements = new Movements(bot);
        defaultMovements.canDig = true;
        bot.pathfinder.setMovements(defaultMovements);

        // Start telemetry reporting loop
        startTelemetryLoop();
    });

    bot.on('chat', (username, message) => {
        if (username === bot.username) return;
        sendEvent('chat', { sender: username, message: message });
    });

    bot.on('health', () => {
        // High priority health update
        sendTelemetry();
    });

    bot.on('entityHurt', (entity) => {
        if (entity === bot.entity) {
            sendEvent('damaged', { health: bot.health, food: bot.food });
        }
    });

    bot.on('death', () => {
        console.log('[Bot] Bot died!');
        sendEvent('death', {});
    });

    bot.on('goal_reached', () => {
        sendEvent('goal_reached', {});
    });

    // ----------------- Window & Modded Screen Events -----------------
    bot.on('windowOpen', (window) => {
        console.log(`[Screen] Window opened: ID=${window.id}, Type=${window.type}, Title=${window.title}`);
        activeWindowData = serializeWindow(window);
        sendEvent('window_opened', { window: activeWindowData });
    });

    bot.on('windowClose', (window) => {
        console.log(`[Screen] Window closed: ID=${window.id}`);
        activeWindowData = null;
        sendEvent('window_closed', { window_id: window.id });
    });

    bot.on('error', (err) => {
        console.error('[Bot] Error:', err);
    });

    bot.on('end', () => {
        console.log('[Bot] Disconnected from server. Reconnecting in 5s...');
        setTimeout(initBot, 5000);
    });
}

function serializeWindow(window) {
    if (!window) return null;
    const slots = [];
    const totalSlots = window.slots ? window.slots.length : 0;

    for (let i = 0; i < totalSlots; i++) {
        const item = window.slots[i];
        if (item) {
            const lore = [];
            let customName = null;
            if (item.nbt && item.nbt.value && item.nbt.value.display) {
                const disp = item.nbt.value.display.value;
                if (disp.Name) customName = disp.Name.value;
                if (disp.Lore && disp.Lore.value && disp.Lore.value.value) {
                    lore.push(...disp.Lore.value.value);
                }
            }

            slots.push({
                slot: i,
                item_name: item.name,
                display_name: customName || item.displayName || item.name,
                count: item.count,
                lore: lore,
                custom_nbt: item.nbt ? { type: item.type } : {}
            });
        }
    }

    return {
        window_id: window.id,
        window_type: window.type || 'unknown',
        title: typeof window.title === 'string' ? window.title : JSON.stringify(window.title || 'Container'),
        total_slots: totalSlots,
        slots: slots,
        properties: window.properties || {}
    };
}

function sendTelemetry() {
    if (!ws || ws.readyState !== WebSocket.OPEN || !bot || !bot.entity) return;

    // Filter surrounding entities (within 16 blocks)
    const nearby = [];
    const botPos = bot.entity.position;

    for (const id in bot.entities) {
        const ent = bot.entities[id];
        if (!ent || ent === bot.entity) continue;
        
        const dist = botPos.distanceTo(ent.position);
        if (dist <= 16.0) {
            const isHostile = isEntityHostile(ent);
            nearby.push({
                id: ent.id,
                name: ent.name || ent.username || 'unknown',
                x: ent.position.x,
                y: ent.position.y,
                z: ent.position.z,
                distance: parseFloat(dist.toFixed(2)),
                is_hostile: isHostile,
                is_approaching: ent.velocity ? ent.velocity.norm() > 0.05 : false,
                in_line_of_sight: bot.canSeeEntity ? bot.canSeeEntity(ent) : true,
                is_ignited: ent.metadata ? ent.metadata[16] === 1 : false
            });
        }
    }

    // Inventory map
    const inventoryMap = {};
    if (bot.inventory && bot.inventory.items) {
        for (const item of bot.inventory.items()) {
            inventoryMap[item.name] = (inventoryMap[item.name] || 0) + item.count;
        }
    }

    const telemetry = {
        type: 'telemetry',
        tick: bot.time ? bot.time.time : 0,
        health: bot.health || 20.0,
        food: bot.food || 20.0,
        saturation: bot.foodSaturation || 5.0,
        oxygen: bot.oxygenLevel || 20.0,
        is_burning: bot.entity.effects ? (bot.entity.effects['fire'] !== undefined) : false,
        is_in_water: bot.entity.isInWater || false,
        is_falling: bot.entity.velocity ? bot.entity.velocity.y < -0.6 : false,
        fall_distance: bot.entity.fallDistance || 0.0,
        x: parseFloat(botPos.x.toFixed(2)),
        y: parseFloat(botPos.y.toFixed(2)),
        z: parseFloat(botPos.z.toFixed(2)),
        yaw: parseFloat(bot.entity.yaw.toFixed(2)),
        pitch: parseFloat(bot.entity.pitch.toFixed(2)),
        dimension: bot.game ? bot.game.dimension : 'minecraft:overworld',
        main_hand: bot.heldItem ? bot.heldItem.name : null,
        off_hand: bot.inventory.slots[45] ? bot.inventory.slots[45].name : null,
        inventory: inventoryMap,
        active_window: activeWindowData,
        nearby_entities: nearby,
        is_moving: bot.pathfinder ? bot.pathfinder.isMoving() : false,
        current_action: bot.pathfinder && bot.pathfinder.isMoving() ? 'pathing' : 'idle'
    };

    ws.send(JSON.stringify(telemetry));
}

function sendEvent(eventName, data) {
    if (!ws || ws.readyState !== WebSocket.OPEN) return;
    ws.send(JSON.stringify({
        type: 'event',
        event_name: eventName,
        data: data
    }));
}

function startTelemetryLoop() {
    setInterval(() => {
        sendTelemetry();
    }, CONFIG.telemetryIntervalMs);
}

function isEntityHostile(entity) {
    if (!entity || !entity.name) return false;
    const name = entity.name.toLowerCase();
    const hostiles = [
        'zombie', 'skeleton', 'creeper', 'spider', 'enderman', 'witch',
        'slime', 'drowned', 'husk', 'stray', 'phantom', 'pillager',
        'ravager', 'vindicator', 'evoker', 'vex', 'warden', 'piglin_brute',
        'blaze', 'ghast', 'magma_cube', 'wither_skeleton', 'wither'
    ];
    return hostiles.includes(name);
}

// ----------------- Generalized Command Handling -----------------

async function handleCommand(cmd) {
    if (!bot) return;

    switch (cmd.command_type) {
        case 'reflex_override':
            await handleReflexOverride(cmd.parameters);
            break;
        case 'goto':
            handleGoto(cmd.parameters);
            break;
        case 'attack_entity':
            handleAttack(cmd.parameters);
            break;
        case 'interact_block':
            await handleInteractBlock(cmd.parameters);
            break;
        case 'click_window_slot':
            await handleClickWindowSlot(cmd.parameters);
            break;
        case 'close_window':
            handleCloseWindow();
            break;
        case 'use_item_continuous':
            await handleUseItemContinuous(cmd.parameters);
            break;
        case 'type_text':
            await handleTypeText(cmd.parameters);
            break;
        case 'baritone_cmd':
            handleBaritoneCommand(cmd.parameters);
            break;
        case 'wait_ticks':
            await new Promise(r => setTimeout(r, (cmd.parameters.ticks || 1) * 50));
            break;
        case 'stop':
            handleStop();
            break;
        default:
            console.log(`[Command] Unknown command type: ${cmd.command_type}`);
    }
}

async function handleReflexOverride(params) {
    const action = params.action;
    console.log(`[Reflex] Executing immediate reflex: ${action}`);

    if (action === 'flee') {
        if (bot.pathfinder) bot.pathfinder.stop();
        bot.setControlState('sprint', true);
        bot.setControlState('back', true);
        bot.setControlState('jump', true);
        setTimeout(() => {
            bot.clearControlStates();
        }, 1200);
    } else if (action === 'raise_shield') {
        bot.activateItem(true);
        setTimeout(() => {
            bot.deactivateItem();
        }, 1000);
    } else if (action === 'attack') {
        const targetId = params.target_id;
        const target = targetId ? bot.entities[targetId] : bot.nearestEntity(e => isEntityHostile(e));
        if (target) {
            await bot.lookAt(target.position.offset(0, target.height * 0.8, 0));
            bot.attack(target);
        }
    } else if (action === 'eat_food') {
        const food = bot.inventory.items().find(i => [
            'cooked_beef', 'cooked_porkchop', 'golden_carrot', 'bread', 'cooked_mutton',
            'cooked_chicken', 'baked_potato', 'apple'
        ].includes(i.name));
        if (food) {
            await bot.equip(food, 'hand');
            await bot.consume();
        }
    } else if (action === 'water_bucket_clutch') {
        const bucket = bot.inventory.items().find(i => i.name === 'water_bucket');
        if (bucket) {
            await bot.equip(bucket, 'hand');
            await bot.look(bot.entity.yaw, -Math.PI / 2, true);
            bot.activateItem();
            setTimeout(async () => {
                bot.activateItem();
            }, 200);
        }
    }
}

async function handleInteractBlock(params) {
    const { x, y, z, sneak = false } = params;
    const blockPos = new Vec3(x, y, z);
    const block = bot.blockAt(blockPos);
    if (!block) {
        console.warn(`[Interact] Block at ${x}, ${y}, ${z} not found in loaded chunks.`);
        return;
    }

    console.log(`[Interact] Interacting with block ${block.name} at (${x}, ${y}, ${z}) | Sneak=${sneak}`);
    await bot.lookAt(blockPos.offset(0.5, 0.5, 0.5));
    if (sneak) bot.setControlState('sneak', true);

    try {
        await bot.activateBlock(block);
    } catch (err) {
        console.error('[Interact] Failed to activate block:', err.message);
    } finally {
        if (sneak) bot.setControlState('sneak', false);
    }
}

async function handleClickWindowSlot(params) {
    const { slot, mouse_button = 0, mode = 0 } = params;
    if (!bot.currentWindow) {
        console.warn(`[Screen] No window currently open to click slot ${slot}`);
        return;
    }

    console.log(`[Screen] Clicking slot ${slot} in window ${bot.currentWindow.id} (button=${mouse_button}, mode=${mode})`);
    try {
        await bot.clickWindow(slot, mouse_button, mode);
        // Refresh active window representation
        activeWindowData = serializeWindow(bot.currentWindow);
    } catch (err) {
        console.error('[Screen] Failed to click window slot:', err.message);
    }
}

function handleCloseWindow() {
    if (bot.currentWindow) {
        console.log(`[Screen] Closing window ${bot.currentWindow.id}`);
        bot.closeWindow(bot.currentWindow);
        activeWindowData = null;
    }
}

async function handleUseItemContinuous(params) {
    const { duration_ms = 1000, sneak = false, offhand = false } = params;
    console.log(`[Item] Using item continuously for ${duration_ms}ms (sneak=${sneak}, offhand=${offhand})`);
    if (sneak) bot.setControlState('sneak', true);
    bot.activateItem(offhand);
    
    await new Promise(r => setTimeout(r, duration_ms));
    bot.deactivateItem();
    if (sneak) bot.setControlState('sneak', false);
}

async function handleTypeText(params) {
    const { text } = params;
    console.log(`[Input] Typing text: "${text}"`);
    // If sign is open, update sign; otherwise send to chat
    bot.chat(text);
}

function handleGoto(params) {
    const { x, y, z, range = 1 } = params;
    console.log(`[Macro] Pathfinding to (${x}, ${y}, ${z})`);
    bot.pathfinder.setGoal(new goals.GoalNear(x, y, z, range));
}

function handleAttack(params) {
    const target = bot.nearestEntity(e => isEntityHostile(e));
    if (target) {
        bot.attack(target);
    }
}

function handleBaritoneCommand(params) {
    const baritoneText = params.command;
    console.log(`[Baritone] Sending command: ${baritoneText}`);
    bot.chat(baritoneText);
}

function handleStop() {
    console.log('[Bot] Stopping all operations.');
    if (bot.pathfinder) bot.pathfinder.stop();
    bot.clearControlStates();
}

// Start services
connectWebSocket();
initBot();
