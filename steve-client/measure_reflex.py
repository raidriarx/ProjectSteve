from src.system1.engine import System1Engine
from src.system1.schemas import BotState
import time,json
for neural in [False,True]:
 engine=System1Engine(use_laya=neural,fallback_to_heuristic=not neural)
 for i in range(6):
  state=BotState(health=18,food=20)
  start=time.perf_counter()
  action=engine.predict_reflex(state)
  print(json.dumps({"laya":neural,"iteration":i,"ms":round((time.perf_counter()-start)*1000,3),"action":action.immediate_action,"invalidate":action.invalidate_plan}),flush=True)
