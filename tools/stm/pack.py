"""Pack STM, https://gtfs.gpmmom.ca/gtfs/gtfs.zip or https://files.mobilitydatabase.org/mdb-748/latest.zip. STM source https://www.stm.info/sites/default/files/gtfs/gtfs_stm.zip"""
import csv,io,zipfile,struct,sys,datetime as dt,itertools
from collections import defaultdict
z=zipfile.ZipFile(sys.argv[1])
def rows(name):
 return csv.DictReader(io.TextIOWrapper(z.open(name+'.txt'),encoding='utf-8-sig'))
def date(s):return dt.datetime.strptime(s,'%Y%m%d').date()
info=next(rows('feed_info'))
first,last=[date(info['feed_'+x+'_date']) for x in ['start','end']]
services=defaultdict(set)
for r in rows('calendar'):
 d=date(r['start_date']); end=date(r['end_date'])
 while d<=end:
  if list(r.values())[1+d.weekday()]=='1':services[r['service_id']].add(d.isoformat())
  d+=dt.timedelta(days=1)
for r in rows('calendar_dates'):
 s=services[r['service_id']]
 (s.add if r['exception_type']=='1' else s.discard)(date(r['date']).isoformat())
routes={r['route_id']:r['route_short_name'] for r in rows('routes') if r['route_type'] in ('0','1','2','3')}
trips={r['trip_id']:(r['service_id'],routes[r['route_id']],r['trip_headsign'],r['shape_id']) for r in rows('trips') if r['route_id'] in routes}
stops={r['stop_id']:r for r in rows('stops')}
ids={}; patterns={}; blocks=defaultdict(io.BytesIO)
def clock(x):
 h,m,s=map(int,x.split(':'));return h*3600+m*60+s
reader=csv.reader(io.TextIOWrapper(z.open('stop_times.txt'),encoding='utf-8-sig'));cols=next(reader)
for trip,group in itertools.groupby(reader,lambda r:r[0]):
 if trip not in trips:continue
 svc,line,head,shape=trips.pop(trip)
 a=sorted(group,key=lambda x:int(x[4]))
 if len(a)<2:continue
 path=tuple((ids.setdefault(r[3],len(ids)) + (65536 if 'drop_off_type' in cols and r[cols.index('drop_off_type')]=='1' else 0),r[cols.index('pickup_type')] in ('','0')) for r in a)
 key=(line,head,path,shape)
 pat=patterns.setdefault(key,len(patterns))
 times=[clock(t) for r in a for t in r[1:3]]
 assert times==sorted(times),a
 blocks[svc].write(struct.pack('>iI'+'H'*(len(times)-1),pat,times[0],*(b-c for b,c in zip(times[1:],times))))
assert not trips,len(trips)
shapes=defaultdict(list)
for row in rows('shapes'):
 shapes[row['shape_id']].append((int(row['shape_pt_sequence']),float(row['shape_pt_lat']),float(row['shape_pt_lon'])))
with open(sys.argv[2],'wb') as out:
 def num(x):out.write(struct.pack('>i',x))
 def string(x):
  b=x.encode();num(len(b));out.write(b)
 string(first.isoformat());string(last.isoformat());num(len(ids))
 for i in ids:
  r=stops[i];string(r['stop_name']+(' · '+r['stop_code'] if r['stop_code'] else ''));out.write(struct.pack('>dd',float(r['stop_lat']),float(r['stop_lon'])))
 num(len(patterns))
 for line,head,path,shape in patterns:
  string(line);string(head);num(len(path))
  for i,yes in path:num(i if yes else ~i)
  num(len(shapes[shape]))
  for _,lat,lon in sorted(shapes[shape]):out.write(struct.pack('>ii',round(lat*1e6),round(lon*1e6)))
 num(len(blocks))
 for svc,b in blocks.items():
  num(len(services[svc]))
  for d in sorted(services[svc]):string(d)
  num(b.tell());out.write(b.getbuffer())
 print(len(routes),len(ids),len(patterns),out.tell())
