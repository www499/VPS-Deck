"""Audit public package coordinates without sending the project, device data, or credentials."""
import json
from pathlib import Path
import subprocess
import sys

def run():
    base = Path('build/evidence')
    modules = [x.split('\t') for x in (base/'runtime.tsv').read_text().splitlines() if x]
    queries = [{'package':{'ecosystem':'Maven','name':n},'version':v} for n,v in modules]
    queries.append({'package':{'ecosystem':'npm','name':'@xterm/xterm'},'version':'6.0.0'})
    results=[]
    for i in range(0,len(queries),40):
        batch = queries[i:i+40]
        response = subprocess.check_output(['curl','--max-time','45','--retry','2','-fsS',
            'https://api.osv.dev/v1/querybatch','-H','Content-Type: application/json',
            '--data-binary','@-'],input=json.dumps({'queries':batch}).encode())
        rows=json.loads(response)['results']
        if len(rows)!=len(batch): raise RuntimeError('Incomplete response')
        for q,r in zip(batch,rows):
            results.append(dict(q,osv=r))
    report = base/'osv.json'
    report.write_text(json.dumps(results,indent=2)+'\n')
    issues=[r for r in results if r['osv'].get('vulns')]
    print('OSV querybatch:',len(results),'coordinates,',len(issues),'with reported advisories')
    for r in issues:
        print(r['package']['name'],r['version'],[v['id'] for v in r['osv']['vulns']])
    return int(bool(issues))

if __name__=='__main__': sys.exit(run())
