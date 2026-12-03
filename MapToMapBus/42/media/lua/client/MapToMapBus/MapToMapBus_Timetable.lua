-- Map to Map Bus: telling players where the buses go.
--
-- Bus news: when a line's bus pulls in, the server tells every player (sandbox
-- Bus news). The timetable: every booth's menu opens a window with the lines
-- calling there, where each goes from here, their fares and next buses, every
-- line's whole route, and the latest bus news.
require "MapToMapBus/MapToMapBus_Core"
require "MapToMapBus/MapToMapBus_Booths"
require "ISUI/ISCollapsableWindow"
require "ISUI/ISRichTextPanel"

local M = MapToMapBus

-- Bus news ------------------------------------------------------------------

M.news = M.news or {}   -- newest last, at most 12

local function hourText(h)
	return string.format("%02d:00", math.floor(h) % 24)
end

local function onNews(module, command, args)
	if module ~= M.MOD_ID or command ~= "news" or not args then return end
	local line = M.lines[args.line]
	if not line then return end
	local text = getText("IGUI_MapToMapBus_News", line.name, hourText(args["until"] or 0), args.stops or 0)
	table.insert(M.news, { text = text, day = M.dayIndex(), hour = M.hour() })
	while #M.news > 12 do table.remove(M.news, 1) end
	for i = 0, getNumActivePlayers() - 1 do
		local p = getSpecificPlayer(i)
		if p and not p:isDead() then HaloTextHelper.addGoodText(p, text) end
	end
end
Events.OnServerCommand.Add(onNews)

-- The parked bus's horn, sent by a server (in single player it plays directly).
Events.OnServerCommand.Add(function(module, command, args)
	if module ~= M.MOD_ID or command ~= "horn" or not args then return end
	M.honk(args.x, args.y, args.z)
end)

-- The timetable window ------------------------------------------------------

local Timetable = ISCollapsableWindow:derive("MapToMapBusTimetable")

function Timetable:createChildren()
	ISCollapsableWindow.createChildren(self)
	local th = self:titleBarHeight()
	self.rich = ISRichTextPanel:new(0, th, self.width, self.height - th - 8)
	self.rich:initialise()
	self.rich.autosetheight = false
	self.rich.clip = true
	self.rich.background = false
	self.rich.marginLeft, self.rich.marginRight = 12, 16
	self:addChild(self.rich)
	self.rich:addScrollBars()
	self.rich.text = self.text
	self.rich:paginate()
end

function Timetable:new(x, y, w, h, title, text)
	local o = ISCollapsableWindow.new(self, x, y, w, h)
	o.title = title
	o.text = text
	o.resizable = false
	return o
end

local function stopNames(list, from)
	local names = {}
	for _, s in ipairs(list) do
		local n = s.name
		if from and s.map ~= from.map then n = n .. " *" end
		table.insert(names, n)
	end
	return table.concat(names, ", ")
end

local function nextBusText(lineId, hasDestinations)
	if not M.enabled() or not M.lineEnabled(lineId) or not hasDestinations then
		return getText("IGUI_MapToMapBus_TT_Off")
	end
	local _, arrive, wait = M.schedule()
	local interval = M.interval(lineId)
	if M.isBoarding(lineId) then
		return getText("IGUI_MapToMapBus_TT_InNow", hourText(arrive + wait))
	end
	local day = M.nextServiceDay(lineId)
	if not day then return getText("IGUI_MapToMapBus_TT_Off") end
	local inDays = day - M.dayIndex()
	local when = inDays == 0 and getText("IGUI_MapToMapBus_Today") or inDays == 1 and getText("IGUI_MapToMapBus_Tomorrow")
		or getText("IGUI_MapToMapBus_InDays", inDays)
	local every = interval == 1 and getText("IGUI_MapToMapBus_TT_Daily") or getText("IGUI_MapToMapBus_TT_EveryDays", interval)
	return getText("IGUI_MapToMapBus_TT_Next", when, hourText(arrive), hourText(arrive + wait), every)
end

-- A line's fare in general: its base, and so much a km (each ride's own
-- price is in the stop menu).
local function fareOf(lineId)
	local item = M.fare(lineId)
	local base, perMile = M.fareRate(lineId)
	if base <= 0 and perMile <= 0 then return getText("IGUI_MapToMapBus_Free") end
	local script = getScriptManager():FindItem(item)
	local name = script and script:getDisplayName() or item
	if perMile <= 0 then return base .. " x " .. name end
	return getText("IGUI_MapToMapBus_FareRate", base .. " x " .. name, string.format("%.2f", perMile))
end

-- Every reachable stop on a line (loaded, or addable in single player
-- when the map is installed and enabled). The express is every reachable hub.
-- Uninstalled or unenabled maps are left out; a line with none is omitted.
local function lineStops(lineId, maps)
	maps = maps or M.loadedMaps()
	local out = {}
	for _, id in ipairs(M.stopOrder) do
		local s = M.stops[id]
		if M.hasLine(s, lineId) and M.reach(s, maps) then table.insert(out, s) end
	end
	return out
end

function M.timetableText(stop)
	M.ensureAutoStops()
	local H, B, N = " <SIZE:medium> <RGB:1,0.85,0.5> ", " <SIZE:small> <RGB:1,1,1> ", " <LINE> "
	local t = {}
	local function add(s) table.insert(t, s) end
	add(H .. getText("IGUI_MapToMapBus_TT_Here", stop.name) .. N .. B)
	if stop.hub then add(getText("IGUI_MapToMapBus_TT_Hub") .. N) end
	for _, lineId in ipairs(M.linesAt(stop)) do
		local line = M.lines[lineId]
		local dests = M.destinations(stop, lineId)
		add(N .. " <RGB:0.6,0.85,1> " .. line.name .. " <RGB:0.75,0.75,0.75> - " .. getText("IGUI_MapToMapBus_Route_" .. (line.kind or "any")) .. " <RGB:1,1,1> " .. N)
		add(nextBusText(lineId, #dests > 0) .. "  " .. getText("IGUI_MapToMapBus_Fare", fareOf(lineId)) .. N)
		add(#dests > 0 and getText("IGUI_MapToMapBus_TT_GoesTo", stopNames(dests, stop)) or getText("IGUI_MapToMapBus_TT_Nowhere"))
		add(N)
	end
	add(N .. "* " .. getText("IGUI_MapToMapBus_TT_OtherMap") .. N)
	add(N .. H .. getText("IGUI_MapToMapBus_TT_AllLines") .. N .. B)
	local maps = M.loadedMaps()
	for _, lineId in ipairs(M.lineOrder) do
		local line = M.lines[lineId]
		local all = lineStops(lineId, maps)
		if #all > 0 then
			add(N .. " <RGB:0.6,0.85,1> " .. line.name .. " <RGB:1,1,1> " .. N .. stopNames(all) .. N)
		end
	end
	if #M.news > 0 then
		add(N .. H .. getText("IGUI_MapToMapBus_TT_News") .. N .. B)
		for i = #M.news, 1, -1 do add(M.news[i].text .. N) end
	end
	return table.concat(t)
end

function M.openTimetable(playerNum, stop)
	local core = getCore()
	local w, h = 520, math.min(560, core:getScreenHeight() - 80)
	local x = (core:getScreenWidth() - w) / 2
	local y = (core:getScreenHeight() - h) / 2
	if M.timetableWindow then M.timetableWindow:close() end
	local win = Timetable:new(x, y, w, h, getText("IGUI_MapToMapBus_TT_Title", stop.name), M.timetableText(stop))
	win:initialise()
	win:addToUIManager()
	win:setTitle(getText("IGUI_MapToMapBus_TT_Title", stop.name))
	M.timetableWindow = win
end
