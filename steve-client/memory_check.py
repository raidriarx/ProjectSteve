import ctypes as c,subprocess as sp,time,csv,sys
from pathlib import Path
def sample():
 m=(c.c_ulonglong*8)();m[0]=64;c.windll.kernel32.GlobalMemoryStatusEx(c.byref(m))
 gpu=sp.check_output(['nvidia-smi','--query-gpu=memory.used,memory.free,utilization.gpu','--format=csv,noheader,nounits'],text=True).strip().split(',')
 return [round(m[i]/2**30,2) for i in (2,4)]+[int(x) for x in gpu]
root=Path(__file__).parent
with (root/'build/resource-samples.csv').open('w',newline='') as f:
 w=csv.writer(f);w.writerow(['seconds','availableGiB','commitHeadroomGiB','vramUsedMiB','vramFreeMiB','gpuPercent'])
 start=time.time()
 for i in range(3):
  row=sample();w.writerow([round(time.time()-start,2),*row]);time.sleep(1)
 if row[1]<7:sys.exit('Skipping launch at low headroom')
 p=sp.Popen([sys.executable,root/'packcheck.py'])
 while p.poll() is None:
  w.writerow([round(time.time()-start,2),*sample()]);f.flush();time.sleep(1)
 print(p.returncode)
