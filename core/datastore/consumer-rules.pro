# Protobuf lite finds a message's fields by the names its generated code lists for it
# (newMessageInfo), so R8 must not rename them; protobuf-javalite ships no rule for this.
# Without it the minified app crashed on launch reading the hiker's settings:
# "Field distanceUnit_ for <class> not found".
-keepclassmembers class app.openhikes.core.datastore.** extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
}
