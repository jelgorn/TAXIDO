"""I25 API37 original Customer regression matrix; new metadata only, historical evidence stays unchanged."""
import argparse,hashlib,json,pathlib,re,subprocess,time
ROOT=pathlib.Path(__file__).resolve().parents[3]
def main(serial,resume=False):
    cache=ROOT/'.cache/cust03/regression'; cache.mkdir(parents=True,exist_ok=True)
    evidence=ROOT/'docs/design/cust03-evidence'; evidence.mkdir(parents=True,exist_ok=True)
    app='eu.taxido.customer.debug'
    def adb(*args):
        return subprocess.run(['adb','-s',serial,*args],capture_output=True,check=True,timeout=300).stdout
    assert adb('emu','avd','name').decode().splitlines()[0].strip()=='taxido_cust02_api37'
    assert adb('shell','getprop','ro.build.version.sdk').decode().strip()=='37'
    build=ROOT/'mobile/customer-android/app/build/outputs/apk'
    adb('install','-r',str(build/'debug/app-debug.apk'))
    adb('install','-r',str(build/'androidTest/debug/app-debug-androidTest.apk'))
    adb('shell','svc','wifi','disable'); adb('shell','svc','data','disable')
    adb('shell','settings','put','secure','show_ime_with_hard_keyboard','1')
    for permission in ('COARSE','FINE'):
        name='android.permission.ACCESS_'+permission+'_LOCATION'
        adb('shell','pm','revoke',app,name)
        adb('shell','pm','set-permission-flags',app,name,'user-set','user-fixed')
    gates=[]
    def instrument(label,cls,landscape=False):
        prior=cache/(label+'.log')
        if resume and prior.exists():
            old=prior.read_text(encoding='utf-8'); match=re.search(r'OK \((\d+) tests?\)',old)
            if match and 'FAILURES!!!' not in old:
                gates.append({'gate':label,'tests':int(match[1]),'status':'PASS','source':'earlier verified execution in this I25 run'})
                print(label,'PASS previously verified',flush=True); return
            (cache/(label+'.prior-failure.log')).write_text(old,encoding='utf-8')
        out=adb('shell','am','instrument','-w','-r','-e','cust01Landscape','yes' if landscape else 'no','-e','class','eu.taxido.customer.'+cls,app+'.test/androidx.test.runner.AndroidJUnitRunner').decode('utf-8',errors='replace')
        (cache/(label+'.log')).write_text(out,encoding='utf-8')
        match=re.search(r'OK \((\d+) tests?\)',out)
        assert match and 'FAILURES!!!' not in out and 'INSTRUMENTATION_FAILED' not in out,out[-9000:]
        gates.append({'gate':label,'tests':int(match[1]),'status':'PASS','failures':0})
        print(label,'PASS',match[1],flush=True)
    adb('shell','wm','fixed-to-user-rotation','enabled')
    adb('shell','settings','put','system','accelerometer_rotation','0')
    adb('shell','wm','density','320')
    try:
        for width in (360,384):
            adb('shell','settings','put','system','user_rotation','0')
            adb('shell','settings','put','system','font_scale','1')
            adb('shell','wm','user-rotation','lock','0')
            adb('shell','wm','size',str(width*2)+'x1600')
            adb('shell','input','keyevent','82')
            instrument('cust-ap01-'+str(width),'AccountProfileDeviceTest')
            instrument('cust02-'+str(width),'CustomerRouteDeviceTest')
            instrument('cust01-'+str(width),'CustomerShellDeviceTest')
            instrument('ds01-'+str(width),'TaxidoComponentDeviceTest')
        adb('shell','settings','put','system','font_scale','2')
        adb('shell','settings','put','system','user_rotation','1')
        adb('shell','wm','user-rotation','lock','1'); time.sleep(2)
        instrument('cust-ap01-landscape','AccountProfileDeviceTest',True)
        instrument('cust02-landscape','CustomerRouteDeviceTest',True)
        instrument('cust01-landscape','CustomerShellDeviceTest',True)
        instrument('ds01-landscape','TaxidoLandscapeDeviceTest',True)
        instrument('google-places-offline-adapter','GooglePlacesAdapterDeviceTest')
        adb('shell','settings','put','system','font_scale','1')
        adb('shell','settings','put','system','user_rotation','0')
        adb('shell','wm','user-rotation','lock','0')
        instrument('i23-ui-keystore','CustomerUiSuite')
        instrument('i24-route-quote','RouteUiDeviceTest')
    finally:
        adb('shell','settings','put','system','font_scale','1')
        adb('shell','settings','put','system','user_rotation','0')
        adb('shell','wm','fixed-to-user-rotation','default')
        for permission in ('COARSE','FINE'):
            adb('shell','pm','clear-permission-flags',app,'android.permission.ACCESS_'+permission+'_LOCATION','user-set','user-fixed')
    result={'status':'PASS','api':37,'avd':'taxido_cust02_api37','gates':gates,'totalTests':sum(item['tests'] for item in gates),'historicalEvidenceChanged':False,'physicalAccessibility':'OPEN','liveGoogle':'BLOCKED'}
    (evidence/'i25-customer-regression-device.json').write_text(json.dumps(result,indent=2)+'\n',encoding='utf-8')
    print('Original Customer device regressions PASS',sum(item['tests'] for item in gates),flush=True)
if __name__=='__main__':
    parser=argparse.ArgumentParser(); parser.add_argument('--serial',required=True); parser.add_argument('--resume',action='store_true'); args=parser.parse_args(); main(args.serial,args.resume)
