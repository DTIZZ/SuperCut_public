# SuperCut R8 rules
#
# No blanket -keep rules: AndroidX, Compose, Media3 and kotlinx.coroutines ship their own
# consumer rules, and SuperCut uses no reflection (the ViewModel is built by an explicit
# factory, enums are only used through valueOf/values, which R8 keeps).
