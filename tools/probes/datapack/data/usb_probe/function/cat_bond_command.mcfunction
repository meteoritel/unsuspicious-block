execute store success storage usb_probe:cat_bond_command observation.setOk int 1 run usb cat bond set 17
execute store success storage usb_probe:cat_bond_command observation.addOk int 1 run usb cat bond add 5
execute store success storage usb_probe:cat_bond_command observation.getOk int 1 store result storage usb_probe:cat_bond_command observation.bond int 1 run usb cat bond get
data modify storage usb_probe:cat_bond_command observation.phase set value "end"
