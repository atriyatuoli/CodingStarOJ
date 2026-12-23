"""Reproduce chapter 6 with agent/.venv/Scripts/python.exe doc/thesis_experiments.py"""
from itertools import product
from pathlib import Path
import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "agent"))
from codingstar_agent.problem_schemas import validate_test_cases, ValidationError

spec = dict(version=2, maxTotalTokens=101, maxBytes=1024, lines=[
    dict(repeat="1", tokens=[dict(name="n", type="INT", min=1, max=100)]),
    dict(repeat="1", tokens=[dict(type="INT", countRef="n")])])

def check(data, samples=(), count=None, **fields):
    cases = [dict(category="NORMAL", inputData=x, rationale="test", **fields) for x in data]
    cases.extend([dict(category="MINIMUM", inputData="1\n8\n", rationale="control"),
                  dict(category="BOUNDARY", inputData="2\n8 9\n", rationale="control")])
    try:
        validate_test_cases({"testCases":cases}, len(cases) if count is None else count+2, samples, spec)
        return "PASS"
    except ValidationError as error:
        return type(error).__name__ + " " + str(error)[:80]

a = "3\n1 2 3\n"
for x in ["1\n-1\n", a, "100\n"+" ".join(["2"]*100), "0\n\n", "101\n"+" ".join(["2"]*101),
          "3\n1 2", "3\n1 2 3 4", "3\n1 x 3", "3\n1 2 3\n4"]:
    print(repr(x[:12]),check([x]))
print(check([a,a.replace("\n","\r\n")]), check([a+"  "],(a,)), check([a,"3\n1  2 3\n"]))
print(check([a],count=2), check([a],answer="3"))
for n in range(1,6):
    print(n,[int(check([str(n)+"\n"+" ".join(["1"]*k)])=="PASS") for k in range(1,6)])
def mutants(x):
    return (max(0,*x),max(x[:-1] or x),max(x[1:] or x),min(x),max(map(abs,x)),x[-1],x[0],max(set(x),key=lambda v:(x.count(v),v)))
def mask(x):
    return tuple(int(y!=max(x)) for y in mutants(x))
universe = [x for n in range(1,6) for x in product(range(-2,3),repeat=n)]
for n in range(1,6):
    group=[x for x in universe if len(x)==n]
    print(n,len(group),list(map(sum,zip(*map(mask,group)))))
print("total",len(universe),list(map(sum,zip(*map(mask,universe)))))
suite=[(1,2),(2,1,2),(-1,),(-1,-2,-2)]
for x in suite:
    print(x,mask(x))
missing=set(range(8))
while missing:
    best=max(universe,key=lambda x:sum(mask(x)[i] for i in missing))
    print(best,mask(best))
    missing.difference_update(i for i,b in enumerate(mask(best)) if b)




from collections import Counter
from math import comb
hist=Counter(mask(x) for x in universe)
print("distribution",sorted(Counter(map(lambda x:sum(mask(x)),universe)).items()))
pairs=Counter()
for u,cu in hist.items():
    for v,cv in hist.items():
        if u<=v:
            pairs[sum(a or b for a,b in zip(u,v))]+=comb(cu,2) if u==v else cu*cv
assert sum(pairs.values())==comb(len(universe),2)
print(sorted(pairs.items()),sum(pairs.values()))
for size in (1,2,5,10,30):
    probabilities=[1-comb(len(universe)-c,size)/comb(len(universe),size) for c in map(sum,zip(*map(mask,universe)))]
    print(size,probabilities[0],sum(probabilities))
print("same as sample",check([a],(a,)))
print("trailing",check([a.rstrip()+"   \n"],(a,)))
print("tabs",check([a,"3\n1\t2 3\n"]))
