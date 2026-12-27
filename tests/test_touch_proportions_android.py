"""Address only the user-approved compact LIST proportions on a hosted emulator."""
import sys
import time
from test_touch_files_android import PHOTO,VIDEO,DOC,PKG,D,seed,grant_storage,enter,all_files,locate,photo_measure,expect,visible,snapshot,long_press,wait,match,tap,notes,dump,bounds,adb,thumb_pixels
from test_space_visual import advanced_space_required, restored_home_categories
from test_touch_files_android import open_advanced_from_space, open_trash, return_after_trash

def size_of(n):
    l,t,r,b=bounds(n)
    return r-l,b-t
def row_file(tree,name):
    return next((n for n in notes(tree) if n.get("content-desc","").startswith(name+", ")),None)
def square_for(name,side,dpi):
    expected=side*dpi/160
    for attempt in range(4):
        locate(name)
        tree=dump()
        row=row_file(tree,name)
        assert row is not None,("Missing row",name)
        imgs=[x for x in row.iter("node") if x.get("class")=="android.widget.ImageView"]
        assert imgs,("Missing thumbnail/icon in hierarchy",name)
        box=max(imgs,key=lambda x:size_of(x)[0]*size_of(x)[1])
        width,height=size_of(box)
        if abs(width-expected)<=3 and abs(height-expected)<=3:
            print("SQUARE",name,width,height,"px",flush=True)
            return row
        # Android reports visible rather than measured bounds. A partially
        # displayed final row is not a smaller icon: scroll it fully into
        # the GridView, then require EXACTLY the same square dimensions.
        grid=next((x for x in notes(tree) if x.get("class")=="android.widget.GridView"),None)
        assert grid is not None and abs(width-expected)<=3 and height<expected,(name,width,height,expected)
        gl,gt,gr,gb=bounds(grid);l,t,r,b=bounds(row)
        assert t==gt or b==gb,(name,"not clipped by scroll viewport",bounds(row),bounds(grid))
        x=(gl+gr)//2; mid=(gt+gb)//2;step=min(int(expected*1.4),(gb-gt)//3)
        delta=-step if b==gb else step
        adb("shell","input","swipe",x,mid,x,mid+delta,400)
        time.sleep(.35)
    raise AssertionError(("Cannot expose full square by ordinary scrolling",name,expected))
def prove_list(name,side,dpi):
    photo_measure(name+"-photo-pixels",side-5,dpi)
    rows=[square_for(f,side,dpi) for f in (PHOTO,VIDEO,DOC)]
    if "-all" in name:
        heights=[size_of(n)[1] for n in rows]
        print("ROW HEIGHTS",name,heights,"px",flush=True)
        assert max(heights)-min(heights)<=max(9,8*dpi/160),(name,heights)
    snapshot(name+"-equal-boxes")
def proof_bin(before,dpi=240):
    # The two original files are synthetic and exact bytes are checked
    # before and after the tray presentation check.
    all_files()
    long_press(locate(PHOTO));expect(lambda t:match(t,"Выбрано файлов · 1"),"one selected")
    tap(locate(DOC));expect(lambda t:match(t,"Выбрано файлов · 2"),"two selected")
    tap(wait("В корзину"));wait("Переместить в корзину?")
    confirm=lambda t:next((n for n in notes(t) if n.get("resource-id")=="android:id/button1" and n.get("text","").casefold()=="в корзину"),None)
    tap(expect(confirm,"explicit move-to-bin"))
    expect(lambda t:match(t,"Связь устройств" if advanced_space_required() else "Корзина") is not None
           and match(t,PHOTO) is None and match(t,DOC) is None,"two hidden files and visible bin")
    open_trash()
    tree=expect(lambda t:t if row_file(t,PHOTO) is not None and row_file(t,DOC) is not None else None,"media and ordinary in tray")
    for f in (PHOTO,DOC):
        row=row_file(tree,f)
        boxes=[size_of(n) for n in row.iter("node") if n.get("class")=="android.widget.ImageView"]
        # Trash image is intentionally excluded from accessibility: verify
        # row geometry and capture actual pixels for independent visual review.
        assert size_of(row)[1]>=52*dpi/160,(f,size_of(row))
    snapshot("compact-tablet-bin",tree)
    tap(expect(lambda t:next((n for n in notes(t) if n.get("resource-id")=="android:id/button1" and "вернуть" in n.get("text","").casefold()),None),"restore both synthetic items"))
    return_after_trash()
    if restored_home_categories():locate(PHOTO)
    else:expect(lambda t:match(t,PHOTO) is not None,"photo restored")
    for f,data in before.items():assert adb("exec-out","cat",D+"/"+f,raw=True)==data,("original changed",f)
    print("PASS compact tray restored original bytes",flush=True)
if __name__=="__main__":
    assert adb("shell","getprop","ro.kernel.qemu").strip()=="1","Disposable emulator only"
    try:
        adb("install","-g",sys.argv[1]);grant_storage();originals=seed()
        for name,w,h,dpi,side in (("tablet-land",1680,1120,240,52),("tablet-port",1120,1680,240,52),("phone-port",810,1710,320,48),("phone-land",1710,810,320,48)):
            enter(name,w,h,dpi)
            if name in ("tablet-land","phone-port"):
                if match(dump(),"Свернуть категории") is not None:tap(wait("Свернуть категории"))
                prove_list(name+"-recent",side,dpi)
                if match(dump(),"Показать категории") is not None:tap(wait("Показать категории"))
            all_files()
            prove_list(name+"-all",side,dpi)
            if name=="tablet-land":
                if advanced_space_required():open_advanced_from_space()
                else:tap(wait("Категории"))
                proof_bin(originals)
            if name in ("tablet-land","phone-port"):
                # The owner's reference is the existing photo/video LIST, not
                # a new grid or a separate design. Verify its precise same box.
                if advanced_space_required():open_advanced_from_space()
                else:tap(wait("Категории"))
                tap(wait("Фото"));tap(wait("Показать списком"))
                wait("Показать галерею")
                square_for(PHOTO,side,dpi)
                snapshot(name+"-photo-category-list")
                tap(wait("Назад"))
                tap(wait("Видео"));wait("Показать галерею")
                square_for(VIDEO,side,dpi)
                snapshot(name+"-video-category-list")
            print("PASS compact rows",name,flush=True)
    except Exception:
        try:snapshot("compact-row-failure")
        except Exception:pass
        raise
    finally:
        adb("shell","wm","size","reset");adb("shell","wm","density","reset")
