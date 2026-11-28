sub init()
    m.intro = m.top.FindNode("intro")
    m.outro = m.top.FindNode("outro")
    m.minimum = m.top.FindNode("minimum")
    m.maximum = m.top.FindNode("maximum")
    m.minimum.ObserveField("fire", "onMinimum")
    m.maximum.ObserveField("fire", "onMaximum")
    m.outro.ObserveField("state", "onOutro")
    m.minDone = false
    m.leaving = false
    m.smooth = RM_Settings().smooth
    if m.smooth then
        m.intro.control = "start"
        m.top.FindNode("eqAnim").control = "start"
    else
        ' Sin Alta fluidez: el icono ya completo, sin animación.
        for each id in ["bg", "ring", "letter", "name", "tagline", "eq"]
            m.top.FindNode(id).opacity = 1
        end for
        m.minimum.duration = 0.8
    end if
    m.minimum.control = "start"
    m.maximum.control = "start"
end sub

sub onMinimum()
    m.minDone = true
    tryFinish()
end sub

sub onMaximum()
    ' Sin red o con un servidor lento la app no se queda en la animación.
    m.top.ready = true
end sub

sub tryFinish()
    if m.leaving or not m.minDone or not m.top.ready then return
    m.leaving = true
    if m.smooth then
        m.outro.control = "start"
    else
        m.top.done = true
    end if
end sub

sub onOutro()
    if m.outro.state = "stopped" then m.top.done = true
end sub
