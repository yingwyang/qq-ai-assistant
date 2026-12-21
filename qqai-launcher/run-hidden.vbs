Option Explicit
Dim sh, cmd, i, a1
Set sh = CreateObject("WScript.Shell")
If WScript.Arguments.Count = 0 Then WScript.Quit 2
cmd = ""
For i = 0 To WScript.Arguments.Count - 1
    a1 = WScript.Arguments(i)
    cmd = cmd & """" & Replace(a1, """", """""") & """ "
Next
WScript.Quit sh.Run(cmd, 0, True)
