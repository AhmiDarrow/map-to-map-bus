-- Map to Map Bus: each world its own world map.
--
-- With several worlds loaded side by side (maps moved apart so none overlap,
-- see MapToMapBus_Relocate.lua), the world map and the mini map show the world
-- the player is standing in: their edges are that world's cells. Riding to
-- another world switches them the next time the world map opens, and the mini
-- map as the player arrives. With one world loaded nothing changes.
-- Nothing here names a map: the world is whatever map folders the ground under
-- the player belongs to (with every folder linked to them by map.info lots=).

require "MapToMapBus/MapToMapBus_Timetable"
require "ISUI/Maps/ISWorldMap"
require "ISUI/Maps/ISMiniMap"

local function boxAt(character)
	local J = MapToMapBusJava
	if not (character and J and J.worldBox) then return nil end
	local ok, s = pcall(J.worldBox, character:getX(), character:getY())
	if not ok or type(s) ~= "string" or s == "" then return nil end
	local a, b, c, d = s:match("^(-?%d+),(-?%d+),(-?%d+),(-?%d+)$")
	if not a then return nil end
	return { tonumber(a), tonumber(b), tonumber(c), tonumber(d), key = s }
end

-- Frame a map panel to the player's world; keep its zoom, centre on the player.
local function frame(mapAPI, character, box)
	if not (mapAPI and box) then return false end
	local ok = pcall(function()
		if mapAPI:getMinXInSquares() == box[1] and mapAPI:getMinYInSquares() == box[2]
			and mapAPI:getMaxXInSquares() == box[3] and mapAPI:getMaxYInSquares() == box[4] then
			return
		end
		local zoom = mapAPI:getZoomF()
		mapAPI:setBoundsInSquares(box[1], box[2], box[3], box[4])
		if zoom == zoom then mapAPI:setZoom(zoom) end
		mapAPI:centerOn(character:getX(), character:getY())
	end)
	return ok
end

-- The world map: framed each time it opens (it is made once and kept).
if ISWorldMap and ISWorldMap.ShowWorldMap then
	local baseShow = ISWorldMap.ShowWorldMap
	function ISWorldMap.ShowWorldMap(playerNum, centerX, centerY, zoom)
		local r = baseShow(playerNum, centerX, centerY, zoom)
		local ui = ISWorldMap_instance
		if ui and ui.mapAPI then
			ui.mtmbStopRefresh = 0
			local character = ui.character or getSpecificPlayer(playerNum or 0)
			local box = boxAt(character)
			if box and ui.mtmbBox ~= box.key and frame(ui.mapAPI, character, box) then
				ui.mtmbBox = box.key
			elseif character and not (centerX and centerY) then
				-- Same world, but far from where the map was last opened (a ride within it):
				-- open on the player rather than where the map was left.
				local x, y = character:getX(), character:getY()
				local last = ui.mtmbAt
				if last and ((x - last[1]) ^ 2 + (y - last[2]) ^ 2) > 1000 * 1000 then
					pcall(function() ui.mapAPI:centerOn(x, y) end)
				end
			end
			if character then ui.mtmbAt = { character:getX(), character:getY() } end
			-- a given centre (a map item's spot) still wins
			if centerX and centerY then pcall(function() ui.mapAPI:centerOn(centerX, centerY) end) end
		end
		return r
	end
end

-- Draw stop markers as an overlay so they do not modify the player's map symbols.
local M = MapToMapBus
local function stopsOnMap(ui)
	local api = ui.mapAPI
	if not M.enabled() or not api or not ui.character then return {} end
	M.ensureAutoStops()
	local maps = M.loadedMaps()
	local x1, y1 = api:getMinXInSquares(), api:getMinYInSquares()
	local x2, y2 = api:getMaxXInSquares(), api:getMaxYInSquares()
	local stops = {}
	for _, id in ipairs(M.stopOrder) do
		local stop = M.stops[id]
		if stop.x >= x1 and stop.x <= x2 and stop.y >= y1 and stop.y <= y2
			and M.stopLoaded(stop, maps) then
			table.insert(stops, stop)
		end
	end
	return stops
end

local function markerPosition(api, stop)
	return api:worldToUIX(stop.x + 0.5, stop.y + 0.5), api:worldToUIY(stop.x + 0.5, stop.y + 0.5)
end

local function markerAt(ui, stops, mouseX, mouseY)
	local nearest, distance = nil, 100
	for _, stop in ipairs(stops) do
		local x, y = markerPosition(ui.mapAPI, stop)
		local d = (x - mouseX)^2 + (y - mouseY)^2
		if d < distance then nearest, distance = stop, d end
	end
	return nearest
end

if ISWorldMap and ISWorldMap.render and ISWorldMap.onRightMouseUp then
	local baseRender = ISWorldMap.render
	function ISWorldMap:render()
		baseRender(self)
		self.mtmbStopRefresh = (self.mtmbStopRefresh or 0) - 1
		if self.mtmbStopRefresh <= 0 then
			self.mtmbStopMarkers = stopsOnMap(self)
			self.mtmbStopRefresh = 60
		end
		local stops = self.mtmbStopMarkers
		for _, stop in ipairs(stops) do
			local x, y = markerPosition(self.mapAPI, stop)
			if x >= 6 and x <= self.width - 6 and y >= 6 and y <= self.height - 6 then
				self:drawRect(x - 6, y - 6, 12, 12, 0.95, 0.12, 0.14, 0.17)
				self:drawRect(x - 4, y - 4, 8, 8, 1, 1, 0.78, 0.30)
			end
		end
		local stop = markerAt(self, stops, self:getMouseX(), self:getMouseY())
		if stop then
			local x, y = markerPosition(self.mapAPI, stop)
			local label = getText("IGUI_MapToMapBus_MapMarker", stop.name)
			local width = getTextManager():MeasureStringX(UIFont.Small, label)
			local left = math.max(0, math.min(x - width / 2 - 5, self.width - width - 10))
			local top = math.max(0, y - 26)
			self:drawRect(left, top, width + 10, 19, 0.9, 0.12, 0.14, 0.17)
			self:drawText(label, left + 5, top + 1, 1, 1, 1, 1, UIFont.Small)
		end
	end

	local baseRightMouseUp = ISWorldMap.onRightMouseUp
	function ISWorldMap:onRightMouseUp(x, y)
		local handled = baseRightMouseUp(self, x, y)
		if handled then return handled end
		local stop = markerAt(self, stopsOnMap(self), x, y)
		if stop then
			M.openTimetable(self.playerNum or 0, stop)
			return true
		end
		return handled
	end
end

-- The mini map: checked every couple of seconds, framed when the player's world changes.
if ISMiniMapInner and ISMiniMapInner.prerender then
	local basePrerender = ISMiniMapInner.prerender
	function ISMiniMapInner:prerender()
		basePrerender(self)
		self.mtmbTick = (self.mtmbTick or 0) - 1
		if self.mtmbTick > 0 then return end
		self.mtmbTick = 120
		local character = getSpecificPlayer(self.playerNum or 0)
		local box = boxAt(character)
		if box and self.mtmbBox ~= box.key and frame(self.mapAPI, character, box) then
			self.mtmbBox = box.key
		end
	end
end
