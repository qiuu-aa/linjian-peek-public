import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import {spawn} from 'node:child_process';
import {once} from 'node:events';

test('real MCP marks rejected completion/send and backend outages as tool errors, preserving diagnostics',async t=>{
  const token='isolated-doorbell-test',requests=[];
  let body={ok:false,business_success:false,error_code:'unsettled_events',unsettled_events:[{event_id:'test-event',diagnosis:'no_decision_recorded'}]},status=200;
  const backend=http.createServer(async(req,res)=>{
    let raw='';for await(const p of req)raw+=p;
    assert.equal(req.url,'/api/command');assert.equal(req.headers['x-auth-token'],token);requests.push(JSON.parse(raw));
    res.writeHead(status,{'Content-Type':'application/json'});res.end(JSON.stringify(body));
  });
  backend.listen(0,'127.0.0.1');await once(backend,'listening');t.after(()=>backend.close());
  const probe=http.createServer();probe.listen(0,'127.0.0.1');await once(probe,'listening');const port=probe.address().port;await new Promise(r=>probe.close(r));
  const child=spawn(process.execPath,['server.js'],{cwd:import.meta.dirname,env:{...process.env,PORT:String(port),LINJIAN_TOKEN:token,LINJIAN_URL:`http://127.0.0.1:${backend.address().port}`,MCP_EVENTS_ENABLED:'true',MCP_EVENTS_SUBSCRIPTION_TOKEN:token},stdio:'ignore'});
  t.after(async()=>{if(child.exitCode===null&&child.signalCode===null){const stopped=once(child,'exit');child.kill();await stopped;}});
  let ready=false;for(let i=0;i<100;i++){try{ready=(await fetch(`http://127.0.0.1:${port}/health`)).ok}catch{}if(ready)break;await new Promise(r=>setTimeout(r,50))}assert.equal(ready,true);
  async function rpc(method,params,bearer=token){const response=await fetch(`http://127.0.0.1:${port}/mcp`,{method:'POST',headers:{Authorization:`Bearer ${bearer}`,'Content-Type':'application/json',Accept:'application/json, text/event-stream'},body:JSON.stringify({jsonrpc:'2.0',id:1,method,params})});const raw=await response.text();return raw.startsWith('{')?JSON.parse(raw):JSON.parse(raw.split('\n').find(l=>l.startsWith('data: ')).slice(6));}
  await rpc('initialize',{protocolVersion:'2025-03-26',capabilities:{},clientInfo:{name:'doorbell-regression',version:'1'}});
  const listed=(await rpc('tools/list',{})).result.tools;
  const receipt=listed.find(t=>t.name==='chat_doorbell_receipt');
  assert.equal(receipt.annotations.readOnlyHint,true);
  assert.equal((await rpc('tools/call',{name:receipt.name,arguments:{}},'invalid')).result.isError,true);
  const complete=listed.find(t=>t.name==='chat_doorbell_complete');
  assert.ok(complete.inputSchema.required.includes('lease_token'));
  assert.equal(complete.annotations.readOnlyHint,false);
  assert.equal(listed.find(t=>t.name==='chat_doorbell_send').annotations.openWorldHint,true);
  const lease_token='a'.repeat(32);
  const typed={name:complete.name,arguments:{lease_token}};
  assert.equal((await rpc('tools/call',typed,'invalid')).result.isError,true);
  assert.equal((await rpc('tools/call',{name:typed.name,arguments:{}})).result.isError,true);
  assert.equal(requests.length,0);
  const rejected=(await rpc('tools/call',typed)).result;
  assert.equal(rejected.isError,true);
  assert.equal(JSON.parse(rejected.content[0].text).error_code,'unsettled_events');
  const sent=requests.pop();
  assert.equal(sent.action,typed.name);
  assert.deepEqual(JSON.parse(sent.text),{lease_token});
  const args={name:'send_phone_command',arguments:{device_id:'android-phone',action:'chat_doorbell_complete',text:JSON.stringify({lease_token:'test-round'})}};
  let result=(await rpc('tools/call',args)).result;assert.equal(result.isError,true);assert.equal(JSON.parse(result.content[0].text).unsettled_events[0].diagnosis,'no_decision_recorded');
  body={ok:true,business_success:true,settled_events:1};result=(await rpc('tools/call',args)).result;assert.equal(result.isError,false);
  body={ok:false,error_code:'lease_expired',request_received:true};args.arguments.action='chat_doorbell_send';result=(await rpc('tools/call',args)).result;assert.equal(result.isError,true);assert.equal(JSON.parse(result.content[0].text).error_code,'lease_expired');
  status=503;body={ok:false,error:'storage unavailable'};result=(await rpc('tools/call',args)).result;assert.equal(result.isError,true);
  assert.equal(requests.length,4);assert.ok(requests.every(r=>r.action.startsWith('chat_doorbell_')));
});
