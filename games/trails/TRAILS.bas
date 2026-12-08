REM TRAILS: light-trail duel for two players
REM One keyboard, or two BBCs joined by RS423
REM (a serial cable, or Beebdroid's serial link)
REM GPL v2, part of Beebdroid
REM BASIC 2 can't use MODE in a PROC: set MODE 2's memory limit here,
REM then change mode with VDU 22 (MODE 7's screen is above HIMEM)
MODE 2
ON ERROR PROCerror
DIM X%(1),Y%(1),D%(1),N%(1),C%(1),S%(1),K%(1,3),H%(1),DX%(3),DY%(3),NAME$(1)
DX%(1)=1:DX%(3)=-1:DY%(0)=1:DY%(2)=-1
C%(0)=1:C%(1)=6:NAME$(0)="RED":NAME$(1)="CYAN"
REM Keys (INKEY numbers): up, right, down, left
K%(0,0)=-73:K%(0,1)=-67:K%(0,2)=-105:K%(0,3)=-98
K%(1,0)=-58:K%(1,1)=-122:K%(1,2)=-42:K%(1,3)=-26
WIN%=5:TICK%=5
REPEAT
L%=FNmenu
PROCmatch
UNTIL FALSE
:
DEF FNmenu
LOCAL k$
VDU 22,7
*FX2,0
*FX4,1
PRINT CHR$141;CHR$129;SPC9;"T R A I L S"
PRINT CHR$141;CHR$129;SPC9;"T R A I L S"
PRINT
PRINT CHR$134;"Leave a trail. Make the other player"
PRINT CHR$134;"hit a wall or a trail first."
PRINT CHR$134;"First to ";WIN%;" wins the match."
PRINT
PRINT CHR$131;" 1";CHR$135;"Two players, one keyboard"
PRINT CHR$131;" 2";CHR$135;"Host a link game: you're";CHR$129;"RED"
PRINT CHR$131;" 3";CHR$135;"Join a link game: you're";CHR$134;"CYAN"
PRINT
PRINT CHR$130;"Keys"
PRINT CHR$135;" RED:  Z left  X right  : up  / down"
PRINT CHR$135;" CYAN: cursor keys"
PRINT CHR$135;" Link games: either set of keys."
PRINT
PRINT CHR$130;"Link games"
PRINT CHR$135;" Join two BBCs with a serial cable,"
PRINT CHR$135;" or use Beebdroid's Serial link"
PRINT CHR$135;" (menu, Serial link, Host or Join)."
PRINT CHR$135;" ESCAPE leaves a game."
REPEAT k$=GET$:UNTIL INSTR("123",k$)
=VAL(k$)-1
:
DEF PROCmatch
LOCAL r%,b%
S%(0)=0:S%(1)=0:OK%=TRUE:GONE%=FALSE
IF L%>0 THEN IF NOT FNconnect THEN ENDPROC
REPEAT
r%=-1
IF L%>0 THEN PROCstartround
IF OK% THEN r%=FNround
IF r%>=0 THEN PROCresult(r%)
UNTIL r%<0 OR S%(0)>=WIN% OR S%(1)>=WIN%
IF r%<0 THEN PROClost:ENDPROC
r%=-(S%(1)=WIN%)
COLOUR C%(r%):PRINT TAB(0,0);SPC20;TAB(4,0);NAME$(r%);" WINS!"
*FX21,0
COLOUR 7:PRINT TAB(0,1);SPC20;TAB(1,1)"SPACE for the menu"
REPEAT UNTIL GET=32
ENDPROC
:
DEF PROCresult(r%)
LOCAL t%
IF r%<2 THEN S%(r%)=S%(r%)+1
PROCscores
IF r%=2 THEN COLOUR 7:PRINT TAB(4,0)"Both crashed!" ELSE COLOUR C%(r%):PRINT TAB(3,0);NAME$(r%);" scores!"
t%=TIME:REPEAT UNTIL TIME>t%+150
ENDPROC
:
REM Returns 0 or 1 for the winner, 2 for a draw, -1 if the link failed
DEF FNround
LOCAL i%,t%,c0%,c1%,lost%
PROCarena
X%(0)=20:Y%(0)=28:D%(0)=1
X%(1)=59:Y%(1)=28:D%(1)=3
FOR i%=0 TO 1:PROCcell(X%(i%),Y%(i%),C%(i%)):NEXT
PROCcountdown
t%=TIME
REPEAT
FOR i%=0 TO 1:N%(i%)=D%(i%):NEXT
IF L%=0 THEN PROCkeys(0,0):PROCkeys(1,1) ELSE PROCkeys(L%-1,0):PROCkeys(L%-1,1):lost%=NOT FNexchange
FOR i%=0 TO 1
IF (N%(i%)+2) MOD 4<>D%(i%) THEN D%(i%)=N%(i%)
X%(i%)=X%(i%)+DX%(D%(i%)):Y%(i%)=Y%(i%)+DY%(D%(i%))
NEXT
c0%=POINT(X%(0)*16+8,Y%(0)*16+8)<>0
c1%=POINT(X%(1)*16+8,Y%(1)*16+8)<>0
IF X%(0)=X%(1) AND Y%(0)=Y%(1) THEN c0%=TRUE:c1%=TRUE
FOR i%=0 TO 1:PROCcell(X%(i%),Y%(i%),C%(i%)):NEXT
REPEAT UNTIL TIME>=t%+TICK%
t%=t%+TICK%
UNTIL c0% OR c1% OR lost%
U%=U%+1
IF lost% THEN =-1
IF c0% AND c1% THEN =2
IF c0% THEN =1
=0
:
REM Player p% steers with key set k%
DEF PROCkeys(p%,k%)
LOCAL d%
FOR d%=0 TO 3
IF INKEY(K%(k%,d%)) AND d%<>D%(p%) THEN N%(p%)=d%
NEXT
ENDPROC
:
REM Swap this tick's directions with the other BBC
DEF FNexchange
LOCAL me%,b%
me%=L%-1
PROCsend(48+N%(me%))
b%=FNwait(300)
IF b%=81 THEN GONE%=TRUE
IF b%<48 OR b%>51 THEN =FALSE
N%(1-me%)=b%-48
=TRUE
:
DEF PROCarena
VDU 22,2,23,1,0;0;0;0;
GCOL 0,7
PROCbox(0,0,79,0):PROCbox(0,57,79,57)
PROCbox(0,0,0,57):PROCbox(79,0,79,57)
PROCscores
ENDPROC
:
DEF PROCscores
COLOUR 1:PRINT TAB(1,1);"RED ";S%(0);" ";
COLOUR 6:PRINT TAB(11,1);"CYAN ";S%(1);" ";
V%=S%(0):W%=S%(1)
ENDPROC
:
DEF PROCcountdown
LOCAL n%,t%
COLOUR 7
FOR n%=3 TO 1 STEP -1
PRINT TAB(9,0);n%
t%=TIME:REPEAT UNTIL TIME>t%+50
NEXT
PRINT TAB(9,0);" "
*FX21,0
ENDPROC
:
DEF PROCcell(x%,y%,c%)
GCOL 0,c%
PROCbox(x%,y%,x%,y%)
ENDPROC
:
REM Filled block of cells, in the current colour
DEF PROCbox(x1%,y1%,x2%,y2%)
MOVE x1%*16,y1%*16:MOVE x2%*16+15,y1%*16
PLOT 85,x1%*16,y2%*16+15:PLOT 85,x2%*16+15,y2%*16+15
ENDPROC
:
REM ---- RS423 link ----
DEF FNconnect
LOCAL b%,t%
CLS
*FX7,7
*FX8,7
*FX2,2
*FX21,1
IF L%=1 THEN PRINT '"Waiting for CYAN to join..." ELSE PRINT '"Joining RED's game..."
PRINT '"ESCAPE to give up."
IF L%=2 THEN REPEAT PROCsend(74):b%=FNwait(50):UNTIL b%=72:=TRUE
REPEAT b%=FNwait(100):UNTIL b%=74
PROCsend(72)
t%=TIME:REPEAT UNTIL TIME>t%+50
*FX21,1
=TRUE
:
REM RED starts each round; both then count down together
DEF PROCstartround
LOCAL b%,t%
OK%=TRUE
IF L%=1 THEN t%=TIME:REPEAT UNTIL TIME>t%+100:PROCsend(82):ENDPROC
b%=FNwait(1000)
IF b%=81 THEN GONE%=TRUE
OK%=(b%=82)
ENDPROC
:
DEF PROCsend(b%)
A%=138:X%=2:Y%=b%:CALL &FFF4
ENDPROC
:
REM Next byte from RS423, or -1 if none arrives within t% centiseconds
DEF FNwait(t%)
LOCAL b%,e%,r%
e%=TIME+t%
REPEAT
A%=145:X%=1:r%=USR(&FFF4)
IF r% AND &1000000 THEN b%=-1 ELSE b%=(r% AND &FF0000) DIV &10000
UNTIL b%>=0 OR TIME>e%
=b%
:
DEF PROClost
VDU 22,7
IF GONE% THEN PRINT '"The other player left the game." ELSE PRINT '"The link to the other BBC was lost."'"Check the serial link, then try again."
PRINT '"Press SPACE.":REPEAT UNTIL GET=32
ENDPROC
:
DEF PROCerror
*FX4,0
*FX2,0
IF ERR=17 AND L%>0 THEN PROCsend(81)
IF ERR=17 THEN RUN
VDU 22,7:REPORT:PRINT " at line ";ERL
END
