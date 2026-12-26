"""
Command Line Entrypoint for Minecraft Steve Autonomous Agent.
"""

import sys
import asyncio
import logging
import argparse
import time

from .agent import MinecraftSteveAgent
from .system1.schemas import BotState, ThreatEntity
from .system1.engine import System1Engine
from .schematics.parser import SchematicParser
from .schematics.bom import BOMCalculator

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] [%(name)s] %(message)s"
)
logger = logging.getLogger("main")

def run_benchmark(use_laya: bool = False):
    """Runs a performance and latency benchmark of System 1 reflex loop."""
    mode_name = "Laya Neural Router" if use_laya else "Deterministic Reflex Safety Engine"
    print(f"=== Running System 1 Reflex Benchmark ({mode_name}) ===")

    engine = System1Engine(use_laya=use_laya, fallback_to_heuristic=True)
    state = BotState(
        health=8.0,
        food=6.0,
        nearby_entities=[
            ThreatEntity(name="Creeper", distance=3.2, is_hostile=True, is_ignited=True),
            ThreatEntity(name="Skeleton", distance=8.0, is_hostile=True)
        ]
    )

    # Warmup
    for _ in range(5):
        engine.predict_reflex(state)

    # Timed run: 100 iterations
    times = []
    for _ in range(100):
        t0 = time.perf_counter()
        decision = engine.predict_reflex(state)
        times.append((time.perf_counter() - t0) * 1000.0)

    avg_ms = sum(times) / len(times)
    min_ms = min(times)
    max_ms = max(times)
    
    print(f"\nResults for 100 reflex evaluations:")
    print(f" - Average Latency: {avg_ms:.3f} ms (budget: 50.0 ms per tick)")
    print(f" - Min Latency:     {min_ms:.3f} ms")
    print(f" - Max Latency:     {max_ms:.3f} ms")
    print(f" - Immediate Action Decision: '{decision.immediate_action}'")
    print(f" - Threat Score Assessment:   {decision.threat_score}")
    print(f" - Macro-Plan Invalidation:   {decision.invalidate_plan}")
    print(f" - Target Tick Budget Status:  {'PASS (<50ms)' if max_ms < 50.0 else 'EXCEEDED'}")
    print("=== Benchmark Finished ===\n")

async def main():
    parser = argparse.ArgumentParser(description="Minecraft Steve Autonomous Agent")
    parser.add_argument("--host", default="127.0.0.1", help="WebSocket bridge host")
    parser.add_argument("--port", type=int, default=8765, help="WebSocket bridge port")
    parser.add_argument("--benchmark", action="store_true", help="Run reflex latency benchmark")
    parser.add_argument("--use-laya", action="store_true", help="Enable neural Laya Router for benchmark/server")
    parser.add_argument("--schematic", type=str, help="Analyze schematic file and print BOM")

    args = parser.parse_args()

    if args.benchmark:
        run_benchmark(use_laya=args.use_laya)
        return

    if args.schematic:
        print(f"Loading schematic: {args.schematic}")
        data = SchematicParser.load(args.schematic)
        bom = BOMCalculator.calculate(data)
        print(bom.summary())
        return

    agent = MinecraftSteveAgent(bridge_host=args.host, bridge_port=args.port, use_laya=args.use_laya)
    await agent.start()

    try:
        # Keep running until keyboard interrupt
        while agent.is_running:
            await asyncio.sleep(1)
    except (KeyboardInterrupt, asyncio.CancelledError):
        logger.info("Shutdown requested.")
    finally:
        await agent.stop()

if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        pass
