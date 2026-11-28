SKIPUNZIP=0
ui_print "- Memasang My Camera sebagai aplikasi sistem"
set_perm_recursive $MODPATH/system/app/MyCamera 0 0 0755 0644
