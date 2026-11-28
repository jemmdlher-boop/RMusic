' RMusic para Roku: punto de entrada del canal.
' args y roInputEvent traen las órdenes del celular (ECP /launch/dev y /input, ver RemoteLogic.brs).

sub Main(args as Dynamic)
    screen = CreateObject("roSGScreen")
    port = CreateObject("roMessagePort")
    screen.SetMessagePort(port)
    scene = screen.CreateScene("MainScene")
    screen.Show()
    scene.ObserveField("exitApp", port)
    input = CreateObject("roInput")
    if input <> invalid then input.SetMessagePort(port)
    if Type(args) = "roAssociativeArray" and args.rmusic_cmd <> invalid then scene.remoteCommand = args
    while true
        msg = Wait(0, port)
        msgType = Type(msg)
        if msgType = "roSGScreenEvent" then
            if msg.IsScreenClosed() then return
        else if msgType = "roSGNodeEvent" then
            if msg.GetField() = "exitApp" and msg.GetData() = true then
                screen.Close()
                return
            end if
        else if msgType = "roInputEvent" then
            if msg.IsInput() then
                info = msg.GetInfo()
                if Type(info) = "roAssociativeArray" and info.rmusic_cmd <> invalid then scene.remoteCommand = info
            end if
        end if
    end while
end sub
