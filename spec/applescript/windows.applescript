on safeText(v)
    try
        if v is missing value then return ""
        return v as text
    on error
        return ""
    end try
end safeText

set sep to character id 9
set eol to character id 10
tell application "__APP__"
    set out to ""
    repeat with w in windows
        set wid to ""
        set gname to ""
        set wname to ""
        set urls to {}
        try
            set wid to (id of w) as text
        end try
        try
            set gname to my safeText(given name of w)
        end try
        try
            set wname to my safeText(name of w)
        end try
        try
            set urls to URL of tabs of w
        end try
        set out to out & wid & sep & gname & sep & wname
        repeat with u in urls
            set out to out & sep & my safeText(contents of u)
        end repeat
        set out to out & eol
    end repeat
    return out
end tell
